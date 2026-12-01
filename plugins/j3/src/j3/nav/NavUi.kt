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
import com.intellij.openapi.vfs.VirtualFile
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
import j3.code.ui.goneParts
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

/** The local file an editor shows, when it is a file navigation may be asked about: on disk, in the j3 window, of a language j3 parses, and not too large. */
internal fun navFile(project: Project?, editor: Editor, anySize: Boolean = false): VirtualFile? {
  if (project == null || project.isDisposed || !J3Workspace.isWorkspace(project)) return null
  val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return null
  if (!file.isInLocalFileSystem || file.isDirectory || langOf(file.name) == null || (!anySize && editor.document.textLength > NAV_TEXT_MAX)) return null
  return file
}

private val UI get() = Dispatchers.EDT + ModalityState.any().asContextElement()

/** Shows [content] where [at] is, or at the caret of [editor]; with [focus] it takes the keys. */
internal fun showNavPopup(editor: Editor, content: JComponent, at: RelativePoint?, focus: Boolean): JBPopup {
  val popup = JBPopupFactory.getInstance().createComponentPopupBuilder(content, if (focus) content else null)
    .setRequestFocus(focus).setFocusable(focus).setCancelOnClickOutside(true).setCancelOnWindowDeactivation(true).setCancelKeyEnabled(focus)
    .setShowBorder(false).setShowShadow(focus).createPopup()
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
internal fun goToDefinition(project: Project, editor: Editor, file: VirtualFile, offset: Int, at: RelativePoint?): Job {
  val nav = CodeNav.of(project)
  val text = editor.document.immutableCharSequence.toString()
  val path = file.path
  val clicked = j3.ui.files.ownerNow(file)
  return nav.scope.launch(Dispatchers.Default) {
    val answer = nav.engine.definition(path, text, offset)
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
      val opened = owner != null && j3.ui.right.openInEditor(project, target.root, target.relative, preview = true, owner = owner, line = target.decl.line)
      NavShown.last = if (opened) "open line=${target.decl.line}" else "say"
      if (!opened) sayAt(editor, goneParts(target), at)
    }
    is NavAnswer.Choose -> {
      NavShown.last = "choose ${answer.found.targets.size} of ${answer.found.total}"
      if (editor.isDisposed) return
      var popup: JBPopup? = null
      val content = candidatesContent(answer.found, answer.ownRoot, appLook(), onOpen = { target ->
        popup?.cancel()
        // Found again where it stands now, off the UI thread, and then opened or said to be gone.
        nav.scope.launch(Dispatchers.Default) {
          val again = nav.engine.reopen(target)
          withContext(UI) { showAnswer(project, editor, clicked, again, at) }
        }
      }, onCancel = { popup?.cancel() })
      popup = showNavPopup(editor, content, at, focus = true)
    }
  }
}

/** The editor and its file that an action of navigation is about; null where there is none. */
internal fun navPlace(context: DataContext): Pair<Editor, VirtualFile>? {
  val editor = CommonDataKeys.EDITOR.getData(context) ?: return null
  val file = navFile(CommonDataKeys.PROJECT.getData(context), editor) ?: return null
  return editor to file
}

internal abstract class NavAction : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT
  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = navPlace(e.dataContext) != null
  }
}

/** ⌘B: the definition of the name at the caret. */
internal class GoToDefinitionAction : NavAction() {
  override fun actionPerformed(e: AnActionEvent) {
    val (editor, file) = navPlace(e.dataContext) ?: return
    goToDefinition(e.project ?: return, editor, file, editor.caretModel.offset, null)
  }
}

/** In a file j3 parses, j3's own three actions go before the platform's for the same key: the platform's find nothing in a file it has no language for. */
internal class NavActionPromoter : ActionPromoter {
  override fun promote(actions: List<AnAction>, context: DataContext): List<AnAction>? {
    if (actions.none { it is NavAction } || navPlace(context) == null) return null
    return actions.sortedBy { if (it is NavAction) 0 else 1 }
  }
}
