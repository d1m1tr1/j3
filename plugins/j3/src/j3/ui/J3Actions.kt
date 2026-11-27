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
data class FrontThread(val threadId: String, val project: String, val canSettle: Boolean, val canStop: Boolean)

/** Nothing here asks the file system: it also runs on the UI thread. */
fun frontThread(thread: J3Thread?): FrontThread? {
  if (thread == null) return null
  return FrontThread(
    thread.id,
    project = thread.projectPath,
    // As in the thread's menu: only a thread with no turn running is settled.
    canSettle = thread.state == ThreadState.IDLE,
    canStop = thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING,
  )
}

/** The threads the list shows, in its order: what [query] finds, without the rows of the groups whose ids are in [collapsed]. */
fun shownThreadIds(
  state: ThreadsPanelState, query: String = "", collapsed: Set<String> = emptySet(), messageHits: List<j3.palette.PaletteItem.MessageItem> = emptyList(),
): List<String> = idsOfShown(state.search(query, messageHits), query, collapsed)

/** The threads of [found], which is what a search for [query] gave, without the rows of the groups in [collapsed]. */
fun idsOfShown(found: ThreadsPanelState, query: String, collapsed: Set<String>): List<String> =
  found.groups.filter { !isCollapsed(it.id, query, collapsed) }.flatMap { group -> group.rows.map { it.threadId } }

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
 * The actions whose key means the j3 action everywhere in the j3 window. `j3.FindInThread` and `j3.CommentForAgent`
 * are not among them: they exist only in their own places, and elsewhere their key is the platform's.
 */
private val KEY_OWNERS = setOf(
  "j3.Palette", "j3.NewThread", "j3.NewThreadInProject", "j3.SettleThread", "j3.NextThread", "j3.PreviousThread", "j3.FocusComposer", "j3.StopTurn",
  "j3.ToggleThreads", "j3.ToggleThreadPanel", "j3.ToggleTerminal", "j3.PinThread",
)

fun ownsItsKey(actionId: String?): Boolean = actionId in KEY_OWNERS

/** Of the actions bound to one key: the positions of those that go [first], and of those that do not run at all. */
data class KeyOrder(val first: List<Int>, val suppressed: List<Int>)

/**
 * What a key press in the j3 window runs when the key belongs to several actions, given their ids. A j3 action that
 * owns its key goes first and the others are taken out, so the key never runs a platform action as well, or instead
 * when the j3 action cannot run now. Null leaves the platform's order as it is. That is so in a modal window: the j3
 * actions do not run there, and its keys stay its own.
 */
fun keyOrder(actionIds: List<String?>, inModalWindow: Boolean = false): KeyOrder? {
  if (inModalWindow) return null
  val (owners, others) = actionIds.indices.partition { ownsItsKey(actionIds[it]) }
  if (owners.isEmpty() || others.isEmpty()) return null
  return KeyOrder(owners, others)
}

/** Applies [keyOrder] in the j3 window. */
internal class J3KeyPromoter : ActionPromoter {
  private fun order(actions: List<AnAction>, context: DataContext): KeyOrder? {
    val project = CommonDataKeys.PROJECT.getData(context) ?: return null
    if (!J3Workspace.isWorkspace(project)) return null
    val manager = ActionManager.getInstance()
    val window = com.intellij.openapi.actionSystem.PlatformCoreDataKeys.CONTEXT_COMPONENT.getData(context)?.let { javax.swing.SwingUtilities.getWindowAncestor(it) ?: it as? java.awt.Window }
    return keyOrder(actions.map { manager.getId(it) }, inModalWindow = window is java.awt.Dialog && window.isModal)
  }

  override fun promote(actions: List<AnAction>, context: DataContext): List<AnAction>? = order(actions, context)?.first?.map { actions[it] }

  override fun suppress(actions: List<AnAction>, context: DataContext): List<AnAction>? = order(actions, context)?.suppressed?.map { actions[it] }
}

/** An action of the j3 window. It is there only in that window, and decides on what the window's controllers keep. */
internal abstract class J3WindowAction : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  protected fun controller(e: AnActionEvent): ThreadsController? = e.project?.takeIf { J3Workspace.isWorkspace(it) }?.service<ThreadsController>()

  /** Whether the action can run now. Reads only what is kept in memory. */
  protected open fun enabled(controller: ThreadsController): Boolean = true

  protected abstract fun perform(project: Project, controller: ThreadsController)

  final override fun update(e: AnActionEvent) {
    val controller = controller(e)
    e.presentation.isVisible = controller != null
    e.presentation.isEnabled = controller != null && enabled(controller)
  }

  final override fun actionPerformed(e: AnActionEvent) {
    val controller = controller(e) ?: return
    // The key can come between an update and now.
    if (enabled(controller)) perform(e.project ?: return, controller)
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

/** Pins the thread in front, or takes its pin off. */
internal class PinThreadAction : J3WindowAction() {
  override fun enabled(controller: ThreadsController) = controller.frontNow() != null
  override fun perform(project: Project, controller: ThreadsController) {
    controller.frontNow()?.let { controller.togglePin(it.threadId) }
  }
}

internal abstract class NeighbourThreadAction(private val forward: Boolean) : J3WindowAction() {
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

internal class StopTurnAction : J3WindowAction() {
  override fun enabled(controller: ThreadsController) = controller.frontNow()?.canStop == true
  override fun perform(project: Project, controller: ThreadsController) {
    controller.frontNow()?.let { controller.stop(it.threadId) }
  }
}
