package j3.nav

import com.intellij.openapi.actionSystem.ActionPromoter
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.JBColor
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import j3.code.Target
import j3.code.langOf
import j3.code.ui.ANSWER_SHOWN_MILLIS
import j3.code.ui.NavLook
import j3.code.ui.Part
import j3.code.ui.answerContent
import j3.code.ui.candidatesContent
import j3.ui.files.Owner
import j3.workspace.J3Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.swing.JComponent
import javax.swing.Timer

/** A file larger than this is not parsed for a click, a hover or its structure: its tab says nothing of names. */
internal const val NAV_TEXT_MAX = 1_000_000

/** The look of the navigation parts in the app: the theme's light or dark, the font of labels and the font of the editor. */
internal fun appLook(): NavLook {
  val mono = EditorColorsManager.getInstance().globalScheme.getFont(EditorFontType.PLAIN)
  return NavLook(!JBColor.isBright(), JBUI.Fonts.label(), mono, JBUIScale.scale(1f))
}

/** What navigation last showed, in counts and kinds only: for the dev commands, which press what the mouse presses. */
internal object NavShown {
  @Volatile var last: String = ""
  @Volatile var popup: JBPopup? = null
  @Volatile var content: JComponent? = null
}

/** The file an editor shows, for navigation: its whole [path] on the disk, what it is called, and whom its tab was opened for. */
internal class NavWhere(val path: String, val name: String, val owner: Owner?)

/**
 * The file an editor shows, when it is a file navigation may be asked about: in the j3 window, of a language j3
 * parses, not too large (unless [anySize]), and either a file on the disk in its tab, or the side of a j3 diff that
 * shows the file as it is now (its document says the path and the thread; the other side shows a revision, which
 * is no file). On the UI thread; reads what is kept in memory.
 */
internal fun navWhere(project: Project?, editor: Editor, anySize: Boolean = false): NavWhere? {
  if (project == null || project.isDisposed || !J3Workspace.isWorkspace(project)) return null
  val document = editor.document
  if (!anySize && document.textLength > NAV_TEXT_MAX) return null
  val diffPath = document.getUserData(j3.ui.chat.J3_DIFF_PATH)
  val diffThread = document.getUserData(j3.ui.chat.J3_DIFF_THREAD)
  if (diffPath != null && diffThread != null) {
    if (document.getUserData(j3.ui.files.J3_DIFF_NOW) != true || langOf(diffPath.substringAfterLast('/')) == null) return null
    val owner = j3.sessions.ThreadSessions.getInstance().store.get(diffThread)?.let { Owner(it.id, it.projectPath, it.workDir) }
    return NavWhere(diffPath, diffPath.substringAfterLast('/'), owner)
  }
  val file = FileDocumentManager.getInstance().getFile(document) ?: return null
  if (!file.isInLocalFileSystem || file.isDirectory || langOf(file.name) == null) return null
  return NavWhere(file.path, file.name, j3.ui.files.ownerNow(file))
}

private val UI get() = Dispatchers.EDT + ModalityState.any().asContextElement()

/** Shows [content] where [at] is, or at the caret of [editor]; with [focus] it takes the keys. */
internal fun showNavPopup(editor: Editor, content: JComponent, at: RelativePoint?, focus: Boolean): JBPopup {
  val popup = JBPopupFactory.getInstance().createComponentPopupBuilder(content, if (focus) content else null)
    .setRequestFocus(focus).setFocusable(focus).setCancelOnClickOutside(true).setCancelOnWindowDeactivation(true).setCancelKeyEnabled(focus)
    .setShowBorder(false).setShowShadow(focus).createPopup()
  // What was shown is let go when it closes: it holds the editor it was shown over.
  popup.addListener(object : com.intellij.openapi.ui.popup.JBPopupListener {
    override fun onClosed(event: com.intellij.openapi.ui.popup.LightweightWindowEvent) {
      if (NavShown.popup === popup) {
        NavShown.popup = null
        NavShown.content = null
      }
    }
  })
  if (at != null) popup.show(at) else popup.showInBestPositionFor(editor)
  NavShown.popup = popup
  NavShown.content = content
  return popup
}

/** One line at the caret, gone after four seconds. */
internal fun sayAt(editor: Editor, parts: List<Part>, at: RelativePoint?) {
  if (parts.isEmpty() || editor.isDisposed) return
  val popup = showNavPopup(editor, answerContent(parts, appLook()), at, focus = false)
  Timer(ANSWER_SHOWN_MILLIS) { popup.cancel() }.apply { isRepeats = false }.start()
}

/** Whom the tab of [target] is opened for, when the click was made in a tab of [clicked]: the same thread, in the folder the target is in. */
internal fun ownerOfTarget(nav: CodeNav, clicked: Owner?, target: Target): Owner? {
  val root = nav.roots().firstOrNull { it.root == target.root } ?: return null
  return Owner(clicked?.threadId ?: root.threadId, root.project, target.root)
}

/**
 * Go to the definition of the name at [offset] of [editor], whose file is [file]: what ⌘-click and ⌘B do. The text
 * is taken here, on the UI thread; the answer is found off it and shown on it: a certain target opens as a
 * read-only preview tab at its line, several are a list to choose from, anything else is one line at the caret.
 * A target is found again in its file right before its tab opens. The job ends when the answer was shown.
 */
internal fun goToDefinition(project: Project, editor: Editor, file: NavWhere, offset: Int, at: RelativePoint?): Job {
  val nav = CodeNav.of(project)
  val text = editor.document.immutableCharSequence.toString()
  val path = file.path
  val clicked = file.owner
  return nav.scope.launch(Dispatchers.Default) {
    val answer = if (j3.code.pluginLanguage(path)) PluginNav.of(project).definition(path, offset) else nav.engine.definition(path, text, offset)
    withContext(UI) { showAnswer(project, editor, clicked, answer, at) }
  }
}

private suspend fun showAnswer(project: Project, editor: Editor, clicked: Owner?, answer: NavAnswer?, at: RelativePoint?) {
  val nav = CodeNav.of(project)
  if (project.isDisposed) return
  when (answer) {
    null -> NavShown.last = "nothing"
    is NavAnswer.Say -> {
      NavShown.last = "say"
      sayAt(editor, answer.parts, at)
    }
    is NavAnswer.Open -> {
      val target = answer.target
      val owner = ownerOfTarget(nav, clicked, target)
      // Read-only, in the preview tab, as from Files; the opener refuses a path that leaves the folder, and a link.
      // The declaration is found again in the text the tab holds, and the folder is asked about right before the tab opens.
      var line: Int? = null
      val said = if (owner == null) NotPlaced(noLongerIn(target.decl.name, target.relative), opened = false, why = "gone")
                 else openChecked(project, nav, target.root, target.relative, owner, noLongerIn(target.decl.name, target.relative)) { text ->
                   (if (j3.code.pluginLanguage(target.relative)) pluginDeclLine(target, text) else nav.engine.declLine(target, text)).also { line = it }
                 }
      NavShown.last = when {
        said == null -> "open line=$line in=${target.relative.substringAfterLast('/')}"
        said.opened -> "top"
        else -> "say ${said.why}"
      }
      // Over the tab that is in front now: the one that opened at its top, or the one of the click.
      if (said != null) sayAt(said.takeIf { it.opened }?.let { FileEditorManagerHelper.front(project) } ?: editor, listOf(Part(said.line)), if (said.opened) null else at)
    }
    is NavAnswer.Choose -> {
      NavShown.last = "choose ${answer.found.targets.size} of ${answer.found.total}"
      if (editor.isDisposed) return
      var popup: JBPopup? = null
      val content = candidatesContent(answer.found, answer.ownRoot, appLook(), onOpen = { target ->
        popup?.cancel()
        // Found again where it stands now, off the UI thread, and then opened or said to be gone.
        nav.scope.launch(Dispatchers.Default) {
          // A place a plugin found is opened as it is: its line is found again in the text the tab holds.
          val again = if (j3.code.pluginLanguage(target.relative)) NavAnswer.Open(target) else nav.engine.reopen(target)
          withContext(UI) { showAnswer(project, editor, clicked, again, at) }
        }
      }, onCancel = { popup?.cancel() })
      popup = showNavPopup(editor, content, at, focus = true)
    }
  }
}

/** What is said instead of a tab at its place: the [line], whether a tab [opened] all the same (at its top), and [why] in one word, for the dev commands. */
internal class NotPlaced(val line: String, val opened: Boolean, val why: String)

internal object FileEditorManagerHelper {
  /** The text editor of the tab in front; null where there is none. On the UI thread. */
  fun front(project: Project): Editor? = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).selectedTextEditor
}

/**
 * Opens the file [relative] of the root [root] in the preview tab, read-only, at the line [place] finds in the text
 * the tab then holds, through the same checks as a reading of the root: the root is asked about off the UI thread
 * right before the tab opens ([CodeNav.rootNow]: still attached, and still the folder that was attached), and once
 * more, from memory, on the UI thread. Null when the tab is at its place. Else what to say: why nothing was opened
 * in a root that is detached or is another folder now ([openRefusal]), or [gone] when the file is not there or the
 * place is no longer in its text (the tab is then at its top). Call on the UI thread.
 */
internal suspend fun openChecked(
  project: Project, nav: CodeNav, root: String, relative: String, owner: Owner, gone: String,
  /** For a tab that is to stand in a column of its own choosing, and to stay: not the preview tab. */
  column: (() -> j3.ui.right.TabColumn)? = null,
  place: suspend (String) -> Int?,
): NotPlaced? {
  val now = java.util.concurrent.atomic.AtomicReference(RootNow.ATTACHED)
  val placed = j3.ui.right.openPlaced(
    project, root, relative, preview = column == null, owner = owner, column = column,
    inside = { nav.rootNow(root).also(now::set) == RootNow.ATTACHED },
    stillWanted = { nav.roots().any { it.root == root }.also { if (!it) now.set(RootNow.DETACHED) } },
    place = place,
  )
  val refusal = openRefusal(now.get(), root)
  return when (placed) {
    j3.ui.right.Placed.OPENED -> null
    j3.ui.right.Placed.AT_TOP -> NotPlaced(gone, opened = true, why = "gone")
    j3.ui.right.Placed.REFUSED -> NotPlaced(refusal ?: gone, opened = false, why = if (refusal != null) now.get().name.lowercase() else "gone")
    // Not wanted any more because its folder was detached meanwhile; a window that is closing says nothing.
    j3.ui.right.Placed.NOT_WANTED -> refusal?.let { NotPlaced(it, opened = false, why = now.get().name.lowercase()) } ?: if (project.isDisposed) null else NotPlaced(gone, opened = false, why = "gone")
  }
}

/** The editor and its file that an action of navigation is about; null where there is none. */
internal fun navPlace(context: DataContext): Pair<Editor, NavWhere>? {
  val editor = CommonDataKeys.EDITOR.getData(context) ?: return null
  val file = navWhere(CommonDataKeys.PROJECT.getData(context), editor) ?: return null
  return editor to file
}

internal abstract class NavAction : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT
  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = navPlace(e.dataContext) != null
  }
}

/**
 * ⌘B, and a click with the command key held: the definition of the name at the caret, or under the pointer. The
 * click is an action with a shortcut of the mouse, as the platform's own is: the platform hands a click to the
 * actions before an editor hears of it.
 */
internal class GoToDefinitionAction : NavAction() {
  override fun actionPerformed(e: AnActionEvent) {
    val (editor, file) = navPlace(e.dataContext) ?: return
    val mouse = e.inputEvent as? java.awt.event.MouseEvent
    if (mouse == null) {
      goToDefinition(e.project ?: return, editor, file, editor.caretModel.offset, null)
      return
    }
    val at = javax.swing.SwingUtilities.convertPoint(mouse.component, mouse.point, editor.contentComponent)
    goToDefinition(e.project ?: return, editor, file, editor.logicalPositionToOffset(editor.xyToLogicalPosition(at)), RelativePoint(mouse))
  }
}

/** In a file j3 parses, j3's own three actions go before the platform's for the same key: the platform's find nothing in a file it has no language for. */
internal class NavActionPromoter : ActionPromoter {
  override fun promote(actions: List<AnAction>, context: DataContext): List<AnAction>? {
    if (actions.none { it is NavAction } || navPlace(context) == null) return null
    return actions.sortedBy { if (it is NavAction) 0 else 1 }
  }
}

/**
 * Opens the declaration [target] for the palette, as a click on a name opens one: found again in its file off the
 * UI thread, then through the checks of a reading of its root, at the line it has in the text its tab holds. For a
 * root that is a thread's own folder, the tab is that thread's. Null when a tab opened; else the line to say,
 * and nothing was opened. Call on the UI thread.
 */
internal suspend fun openSymbol(project: Project, target: j3.code.Target, column: (() -> j3.ui.right.TabColumn)?): String? {
  val nav = CodeNav.of(project)
  val again = withContext(Dispatchers.Default) { nav.engine.reopen(target) }
  if (project.isDisposed) return null
  val found = (again as? NavAnswer.Open)?.target ?: return (again as? NavAnswer.Say)?.parts?.joinToString("") { it.text } ?: noLongerIn(target.decl.name, target.relative)
  val root = nav.roots().firstOrNull { it.root == found.root } ?: return noLongerIn(found.decl.name, found.relative)
  val owner = Owner(root.threadId, root.project, found.root)
  val said = openChecked(project, nav, found.root, found.relative, owner, noLongerIn(found.decl.name, found.relative), column) { text -> nav.engine.declLine(found, text) }
  // A tab that opened at its top because its text no longer holds the name says so over itself, as after a click.
  if (said != null && said.opened) FileEditorManagerHelper.front(project)?.let { sayAt(it, listOf(Part(said.line)), null) }
  return said?.takeIf { !it.opened }?.line
}
