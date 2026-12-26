package j3.ui

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPromoter
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.ui.chat.ComposerRequests
import j3.workspace.J3Workspace

/**
 * The thread whose tab is in front, as the actions with a key need it. [project] is the folder it works for.
 * Kept in memory, so an action can look at it on every key press.
 */
data class FrontThread(val threadId: String, val project: String, val canSettle: Boolean, val canStop: Boolean, val canArchive: Boolean = false)

/** Nothing here asks the file system: it also runs on the UI thread. */
fun frontThread(thread: J3Thread?): FrontThread? {
  if (thread == null) return null
  return FrontThread(
    thread.id,
    project = thread.projectPath,
    // As in the thread's menu: only a thread with no turn running is settled.
    canSettle = thread.state == ThreadState.IDLE && !inTerminal(thread),
    canStop = thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING,
    // As in the thread's menu: only a settled thread that is not archived yet.
    canArchive = j3.threads.canArchive(thread),
  )
}

/** The threads the list shows, in its order: what [query] finds, without the rows of the groups whose ids are in [collapsed]. */
fun shownThreadIds(
  state: ThreadsPanelState, query: String = "", collapsed: Set<String> = emptySet(), messageHits: List<j3.palette.PaletteItem.MessageItem> = emptyList(),
): List<String> = idsOfShown(state.search(query, messageHits), query, collapsed)

/** The threads of [found], which is what a search for [query] gave, without the rows of the groups in [collapsed]. */
fun idsOfShown(found: ThreadsPanelState, query: String, collapsed: Set<String>): List<String> =
  idsOfShown(threadListItems(found, query, collapsed, closedKids = emptySet()))

/** While searching, everything found is shown: a match hidden in a closed group would look like no match. */
fun isCollapsed(group: String, query: String, collapsed: Set<String>): Boolean = group in collapsed && query.isBlank()

/**
 * [front] if it is about the thread whose tab is in front right now. What is kept about that thread follows the
 * tab by a moment, and a key pressed in that moment must not act on the tab before.
 */
fun currentFront(front: FrontThread?, visibleId: String?): FrontThread? = front?.takeIf { it.threadId == visibleId }

/**
 * The thread after or before [currentId] in [rows], round and round. With no thread in front, or one that is not in
 * the list, it is the first or the last. Null when there is no other thread to go to.
 */
fun neighbourThread(rows: List<String>, currentId: String?, forward: Boolean): String? {
  if (rows.isEmpty()) return null
  val at = rows.indexOf(currentId)
  if (at < 0) return if (forward) rows.first() else rows.last()
  if (rows.size == 1) return null
  return rows[if (forward) (at + 1) % rows.size else (at - 1 + rows.size) % rows.size]
}

/**
 * The keys that j3 gives a meaning in its window, each with its action. `j3.FindInThread` and `j3.CommentForAgent`
 * are not among them: they exist only in their own places, and elsewhere their key is the platform's.
 */
enum class J3Key(val actionId: String) {
  PALETTE("j3.Palette"),
  NEW_THREAD("j3.NewThread"),
  NEW_THREAD_IN_PROJECT("j3.NewThreadInProject"),
  NEW_BROWSER_TAB("j3.NewBrowserTab"),
  SETTLE("j3.SettleThread"),
  NEXT_THREAD("j3.NextThread"),
  PREVIOUS_THREAD("j3.PreviousThread"),
  FOCUS_COMPOSER("j3.FocusComposer"),
  STOP("j3.StopTurn"),
  TOGGLE_THREADS("j3.ToggleThreads"),
  TOGGLE_FILES("j3.ToggleFiles"),
  TOGGLE_CHANGES("j3.ToggleChanges"),
  TOGGLE_TERMINAL("j3.ToggleTerminal"),
  TOGGLE_GIT_LOG("j3.ToggleGitLog"),
  TOGGLE_PLAN("j3.TogglePlan"),
  TOGGLE_DETAILS("j3.ToggleDetails"),
  TOGGLE_USAGES("j3.ToggleUsages"),
  PIN("j3.PinThread"),
  MODEL_PICKER("j3.ModelPicker"),
  MARK_UNREAD("j3.MarkUnread");

  companion object {
    fun of(actionId: String?): J3Key? = entries.firstOrNull { it.actionId == actionId }
  }
}

/** Where the keyboard focus is when a key is pressed. */
enum class FocusKind {
  /** A thread's conversation. */
  CHAT,
  /** A text editor that is not a thread's conversation: a file, a preview, a console. */
  TEXT_EDITOR,
  TERMINAL,
  DIFF,
  /** The thread list, a tool window, the window itself. */
  OTHER;

  /** The platform has actions of its own for most keys here. */
  val platformFirst: Boolean get() = this == TEXT_EDITOR || this == TERMINAL || this == DIFF
}

/** The keys that are j3's in an editor, a terminal and a diff too: the palette and the tool windows. */
private val KEYS_EVERYWHERE = setOf(
  J3Key.PALETTE, J3Key.TOGGLE_THREADS, J3Key.TOGGLE_FILES, J3Key.TOGGLE_CHANGES, J3Key.TOGGLE_TERMINAL, J3Key.TOGGLE_GIT_LOG, J3Key.TOGGLE_PLAN, J3Key.TOGGLE_DETAILS, J3Key.TOGGLE_USAGES,
)

/**
 * Whether the j3 action of [key] takes the key from every other action bound to it. It does so only while it can
 * run, and with the focus in an editor, a terminal or a diff only for the palette and the layout keys.
 */
fun promote(j3ActionEnabled: Boolean, key: J3Key, focus: FocusKind): Boolean =
  j3ActionEnabled && (!focus.platformFirst || key in KEYS_EVERYWHERE)

fun ownsItsKey(actionId: String?): Boolean = J3Key.of(actionId) != null

/** Of the actions bound to one key: the positions of those that go [first]. The others stay, behind them. */
data class KeyOrder(val first: List<Int>) {
  /** The positions of all [count] actions in the order a key press tries them: the first that is enabled runs. */
  fun tried(count: Int): List<Int> = first + (0 until count).filter { it !in first }
}

/**
 * What a key press in the j3 window tries first when the key belongs to several actions, given their ids. A j3
 * action that [promote] accepts goes first. [enabled] says whether a j3 action can run now. With the focus in an
 * editor, a terminal or a diff, the other actions go before a j3 action that is not promoted. No action is taken
 * off the key: what is enabled is decided again when the key is acted on, and the j3 action can be disabled by then.
 * Null leaves the platform's order as it is. That is so in a modal window: the j3 actions do not run there, and
 * its keys stay its own.
 */
fun keyOrder(
  actionIds: List<String?>, inModalWindow: Boolean = false, focus: FocusKind = FocusKind.OTHER,
  /** The positions of the actions whose key holds only in the window that has the focus ([j3.ui.right.WindowKeyAction]). They go first: the focus is in their window. */
  ofWindow: List<Int> = emptyList(),
  enabled: (String) -> Boolean = { true },
): KeyOrder? {
  if (inModalWindow) return null
  if (ofWindow.isNotEmpty()) return KeyOrder(ofWindow)
  val (owners, others) = actionIds.indices.partition { ownsItsKey(actionIds[it]) }
  if (owners.isEmpty() || others.isEmpty()) return null
  val promoted = owners.filter { at -> val id = actionIds[at]!!; promote(enabled(id), J3Key.of(id)!!, focus) }
  if (promoted.isNotEmpty()) return KeyOrder(promoted)
  return if (focus.platformFirst) KeyOrder(others) else null
}

/** Where the focus is, from what the focused component says about itself. Reads only the context. */
internal fun focusKind(context: DataContext): FocusKind {
  val component = com.intellij.openapi.actionSystem.PlatformCoreDataKeys.CONTEXT_COMPONENT.getData(context)
  val editor = CommonDataKeys.EDITOR.getData(context)
  // The classic terminal draws itself: its panel is the focused component, or holds it.
  if (generateSequence(component) { it.parent }.any { com.intellij.terminal.JBTerminalPanel::class.java.isInstance(it) }) return FocusKind.TERMINAL
  val terminalEditor = with(org.jetbrains.plugins.terminal.block.util.TerminalDataContextUtils) { context.terminalEditor }
  if (terminalEditor != null && isTerminalEditor(terminalEditor)) return FocusKind.TERMINAL
  if (com.intellij.diff.tools.util.DiffDataKeys.DIFF_VIEWER.getData(context) != null || editor?.editorKind == com.intellij.openapi.editor.EditorKind.DIFF) return FocusKind.DIFF
  if (editor != null) return FocusKind.TEXT_EDITOR
  if (CommonDataKeys.VIRTUAL_FILE.getData(context) is j3.ui.chat.ThreadVirtualFile) return FocusKind.CHAT
  return FocusKind.OTHER
}

private fun isTerminalEditor(editor: com.intellij.openapi.editor.Editor): Boolean = with(org.jetbrains.plugins.terminal.block.util.TerminalDataContextUtils) {
  editor.isReworkedTerminalEditor || editor.isPromptEditor || editor.isOutputEditor || editor.isAlternateBufferEditor
}

/** Applies [keyOrder] in the j3 window. It is the last promoter asked, so what it puts first stays first. */
internal class J3KeyPromoter : ActionPromoter {
  /** [focus] is given by the dev command that lists the keys; a key press reads it from [context]. */
  internal fun order(actions: List<AnAction>, context: DataContext, focus: FocusKind? = null): KeyOrder? {
    val project = CommonDataKeys.PROJECT.getData(context) ?: return null
    if (!J3Workspace.isWorkspace(project)) return null
    val manager = ActionManager.getInstance()
    val ids = actions.map { manager.getId(it) }
    val ofWindow = actions.indices.filter { actions[it] is j3.ui.right.WindowKeyAction }
    if (ids.none { ownsItsKey(it) } && ofWindow.isEmpty()) return null
    val window = com.intellij.openapi.actionSystem.PlatformCoreDataKeys.CONTEXT_COMPONENT.getData(context)?.let { javax.swing.SwingUtilities.getWindowAncestor(it) ?: it as? java.awt.Window }
    return keyOrder(ids, inModalWindow = window is java.awt.Dialog && window.isModal, focus = focus ?: focusKind(context), ofWindow = ofWindow) { id ->
      canRun(actions[ids.indexOf(id)], context)
    }
  }

  /**
   * Whether [action] is enabled in [context]: its `update` on a copy of its presentation, on the thread this runs
   * on. The j3 actions with a key read only what is kept in memory.
   */
  private fun canRun(action: AnAction, context: DataContext): Boolean {
    val event = AnActionEvent.createEvent(action, context, action.templatePresentation.clone(), "j3.keys", com.intellij.openapi.actionSystem.ActionUiKind.NONE, null)
    return try {
      action.update(event)
      event.presentation.isEnabled
    }
    catch (e: com.intellij.openapi.progress.ProcessCanceledException) {
      throw e
    }
    catch (_: Exception) {
      false
    }
  }

  override fun promote(actions: List<AnAction>, context: DataContext): List<AnAction>? = order(actions, context)?.first?.map { actions[it] }
}

/** An action of the j3 window. It is there only in that window, and decides on what the window's controllers keep. */
internal abstract class J3WindowAction : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  protected fun controller(e: AnActionEvent): ThreadsController? = e.project?.takeIf { J3Workspace.isWorkspace(it) }?.service<ThreadsController>()

  /** Whether the action can run now. Reads only what is kept in memory. */
  protected open fun enabled(controller: ThreadsController): Boolean = true

  /** Whether the action is for the place the event comes from. */
  protected open fun here(e: AnActionEvent): Boolean = true

  /** Whether the action is in the menu that asks. */
  protected open fun shown(e: AnActionEvent): Boolean = true

  /** Sets the words and the icon for the place that asks. */
  protected open fun look(e: AnActionEvent) {}

  protected abstract fun perform(project: Project, controller: ThreadsController)

  /** [perform], for an action that needs to know where it was asked from. */
  protected open fun perform(e: AnActionEvent, project: Project, controller: ThreadsController) = perform(project, controller)

  final override fun update(e: AnActionEvent) {
    val controller = controller(e)
    e.presentation.isVisible = controller != null && shown(e)
    look(e)
    e.presentation.isEnabled = controller != null && here(e) && enabled(controller)
  }

  final override fun actionPerformed(e: AnActionEvent) {
    val controller = controller(e) ?: return
    // The key can come between an update and now.
    if (here(e) && enabled(controller)) perform(e, e.project ?: return, controller)
  }
}

internal class NewThreadAction : J3WindowAction() {
  override fun perform(project: Project, controller: ThreadsController) = controller.actions.newThread()
}

/** A new thread in the project of the thread in front. */
internal class NewThreadInProjectAction : J3WindowAction() {
  override fun enabled(controller: ThreadsController) = controller.frontNow() != null
  override fun perform(project: Project, controller: ThreadsController) {
    // A thread with no project in front gives another thread with no project: the folder is checked where the thread is made.
    controller.frontNow()?.let { controller.newThreadIn(it.project) }
  }
}

internal class SettleThreadAction : J3WindowAction() {
  override fun enabled(controller: ThreadsController) = controller.frontNow()?.canSettle == true
  override fun perform(project: Project, controller: ThreadsController) {
    controller.frontNow()?.let { controller.settleIfIdle(it.threadId) }
  }
}

/** Archives the thread in front, as its row's menu does: only a settled one. */
internal class ArchiveThreadAction : J3WindowAction() {
  override fun enabled(controller: ThreadsController) = controller.frontNow()?.canArchive == true
  override fun perform(project: Project, controller: ThreadsController) {
    controller.frontNow()?.let { controller.archive(it.threadId) }
  }
}

/** Pins the thread in front, or takes its pin off. */
internal class PinThreadAction : J3WindowAction() {
  override fun enabled(controller: ThreadsController) = controller.frontNow() != null
  override fun perform(project: Project, controller: ThreadsController) {
    controller.frontNow()?.let { controller.togglePin(it.threadId) }
  }
}

/** Marks the thread in front unread, or read again when it was marked so. */
internal class MarkUnreadAction : J3WindowAction() {
  override fun enabled(controller: ThreadsController) = controller.frontNow() != null
  override fun perform(project: Project, controller: ThreadsController) {
    controller.frontNow()?.let { controller.toggleUnread(it.threadId) }
  }
}

internal abstract class NeighbourThreadAction(private val forward: Boolean) : J3WindowAction() {
  // With the focus in a diff tab the same key goes to the next changed file ([j3.ui.diff.NextFileAction]).
  override fun here(e: AnActionEvent): Boolean = !j3.ui.diff.keyGoesToFile(j3.ui.diff.focusInDiffTab(e))

  private fun target(controller: ThreadsController) = neighbourThread(controller.shownIds(), controller.visibleId(), forward)
  override fun enabled(controller: ThreadsController) = target(controller) != null
  override fun perform(project: Project, controller: ThreadsController) {
    target(controller)?.let { controller.actions.open(it) }
  }
}

internal class NextThreadAction : NeighbourThreadAction(true)
internal class PreviousThreadAction : NeighbourThreadAction(false)

/** Puts the caret in the message box of the thread in front. */
internal class FocusComposerAction : J3WindowAction() {
  override fun enabled(controller: ThreadsController) = controller.visibleId() != null
  override fun perform(project: Project, controller: ThreadsController) {
    val id = controller.visibleId() ?: return
    // The tab first: the focus may be in the thread list or in the terminal.
    controller.actions.open(id)
    ComposerRequests.focus(id)
  }
}

/**
 * Opens the dialog "Project commands": for the thread in front, or else for the project the list is on. It creates
 * and changes the project's `j3.json`.
 */
internal class ProjectCommandsAction : J3WindowAction() {
  override fun enabled(controller: ThreadsController) = controller.visibleId() != null || controller.projectFilter.value?.let { it != SCRATCH_PROJECT } == true
  override fun perform(project: Project, controller: ThreadsController) {
    val front = controller.visibleId()
    val picked = controller.projectFilter.value?.takeIf { it != SCRATCH_PROJECT }
    j3.actions.openProjectCommands(project, folder = {
      // Asked of the file system here, off the UI thread: a thread with no project has no commands.
      val thread = front?.let { j3.sessions.ThreadSessions.getInstance().store.get(it) }
      if (thread != null) j3.actions.commandsFolders(thread) else picked?.takeIf { !j3.threads.Scratch.isScratch(it) }?.let { it to it }
    })
  }
}

/** Opens the agent, model and effort picker of the thread in front. */
internal class ModelPickerAction : J3WindowAction() {
  override fun enabled(controller: ThreadsController) = controller.visibleId() != null
  override fun perform(project: Project, controller: ThreadsController) {
    val id = controller.visibleId() ?: return
    controller.actions.open(id)
    ComposerRequests.openPicker(id)
  }
}

internal class StopTurnAction : J3WindowAction() {
  override fun enabled(controller: ThreadsController) = controller.frontNow()?.canStop == true
  override fun perform(project: Project, controller: ThreadsController) {
    controller.frontNow()?.let { controller.stop(it.threadId) }
  }
}
