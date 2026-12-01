package j3.nav

import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.content.ContentFactory
import j3.code.Target
import j3.code.UsageResult
import j3.code.ui.UsagesPanel
import j3.code.ui.candidatesContent
import j3.ui.chat.ComposerRequests
import j3.ui.files.Owner
import j3.workspace.J3Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The id of the bottom tool window that shows usages. */
internal const val USAGES_WINDOW = "j3.Usages"

/**
 * What the bottom tab `Usages` shows: the last result of Find usages, and for which thread. `Add to message` puts
 * the list, as text, into the message box of that thread (the thread of the file the search began in, else the
 * thread in front), and brings its tab forward: nothing is sent. A row opens its file at the line, read-only.
 */
@Service(Service.Level.PROJECT)
internal class UsagesShown(private val project: Project) {
  @Volatile var result: UsageResult? = null
    private set
  private var ownRoot: String? = null
  private var owner: Owner? = null
  private var panel: UsagesPanel? = null

  /** What `Add to message` last put into a box, as its length and the thread: for a dev command. Never the text. */
  @Volatile var added: Pair<String, Int>? = null

  /** On the UI thread: the panel of the window, made once. */
  fun panel(): UsagesPanel = panel ?: UsagesPanel(appLook(), onOpen = { hit ->
    val nav = CodeNav.of(project)
    val root = nav.roots().firstOrNull { it.root == hit.root } ?: return@UsagesPanel
    val to = Owner(owner?.threadId ?: root.threadId, root.project, hit.root)
    nav.scope.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      j3.ui.right.openInEditor(project, hit.root, hit.relative, preview = true, owner = to, line = hit.line)
    }
  }, onAddToMessage = ::addToMessage, scroll = { JBScrollPane(it) }).also { made ->
    panel = made
    result?.let { made.show(it, ownRoot) }
  }

  /** `Add to message`: into the box of the thread the usages were asked for, unsent. */
  fun addToMessage(text: String) {
    val threads = project.service<j3.ui.ThreadsController>()
    val threadId = owner?.threadId ?: threads.frontNow()?.threadId ?: return
    ComposerRequests.insertWhenShown(threadId, text)
    threads.actions.open(threadId)
    added = threadId to text.length
  }

  /** On the UI thread: shows [found], asked from a file of [from], and brings the window up. */
  fun show(found: UsageResult, root: String, from: Owner?) {
    result = found
    ownRoot = root
    owner = from
    val window = ToolWindowManager.getInstance(project).getToolWindow(USAGES_WINDOW) ?: return
    window.setAvailable(true)
    window.show { panel().let { it.show(found, root); it.focusTarget().requestFocusInWindow() } }
  }
}

/** The bottom tab `Usages` (board `Usages`): beside Terminal and Git log, on its stripe once there is a result to show. */
internal class UsagesWindowFactory : ToolWindowFactory, DumbAware {
  override fun shouldBeAvailable(project: Project): Boolean = false
  override suspend fun isApplicableAsync(project: Project): Boolean = J3Workspace.isWorkspace(project)

  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    val content = ContentFactory.getInstance().createContent(project.service<UsagesShown>().panel(), "", false)
    content.isCloseable = false
    toolWindow.contentManager.addContent(content)
  }
}

/**
 * Find the usages of the name at [offset] of [editor], whose file is [file]: what ⌥F7 does. Searched off the UI
 * thread, in the thread's own folder and the project's other repositories; shown in the bottom tab. Several
 * declarations are chosen from first; anything else is one line at the caret.
 */
internal fun findUsages(project: Project, editor: Editor, file: VirtualFile, offset: Int): Job {
  val nav = CodeNav.of(project)
  val text = editor.document.immutableCharSequence.toString()
  val from = j3.ui.files.ownerNow(file)
  val ui = Dispatchers.EDT + ModalityState.any().asContextElement()
  fun shown(answer: UsagesAnswer?) {
    if (project.isDisposed) return
    when (answer) {
      null -> NavShown.last = "nothing"
      is UsagesAnswer.Say -> {
        NavShown.last = "say"
        sayAt(editor, answer.parts, null)
      }
      is UsagesAnswer.Found -> {
        NavShown.last = "usages certain=${answer.result.certain} byName=${answer.result.byName} files=${answer.result.files}"
        project.service<UsagesShown>().show(answer.result, answer.ownRoot, from)
      }
      is UsagesAnswer.Choose -> {
        NavShown.last = "choose ${answer.found.targets.size} of ${answer.found.total}"
        if (editor.isDisposed) return
        var popup: JBPopup? = null
        val content = candidatesContent(answer.found, answer.ownRoot, appLook(), onOpen = { target: Target ->
          popup?.cancel()
          nav.scope.launch(Dispatchers.Default) {
            val of = nav.engine.usagesOf(target, answer.ownRoot)
            withContext(ui) { shown(of) }
          }
        }, onCancel = { popup?.cancel() })
        popup = showNavPopup(editor, content, null, focus = true)
      }
    }
  }
  return nav.scope.launch(Dispatchers.Default) {
    val answer = nav.engine.usagesAt(file.path, text, offset)
    withContext(ui) { shown(answer) }
  }
}

/** ⌥F7: the usages of the name at the caret, in the bottom tab `Usages`. */
internal class FindUsagesAction : NavAction() {
  override fun actionPerformed(e: AnActionEvent) {
    val (editor, file) = navPlace(e.dataContext) ?: return
    findUsages(e.project ?: return, editor, file, editor.caretModel.offset)
  }
}
