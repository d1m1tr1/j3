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
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.content.ContentFactory
import j3.code.Target
import j3.code.UsageResult
import j3.code.ui.UsagesPanel
import j3.code.ui.candidatesContent
import j3.ui.files.Owner
import j3.workspace.J3Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the button says while there is no list. */
internal const val ADD_TO_MESSAGE_NO_LIST = "Find usages first"

/** What is said for a row whose line is no longer in its file. */
internal const val USAGE_GONE = "This usage is no longer in its file."

/** The id of the bottom tool window that shows usages. */
internal const val USAGES_WINDOW = "j3.Usages"

/**
 * What the bottom tab `Usages` shows: the last result of Find usages, and of which project. `Add to message` puts
 * the list into the message box of the thread in front as a quoted block of that project, headed with what was
 * searched and the project ([usagesQuote]), and only when that thread is of the project ([usagesAdd]); any other
 * thread in front, or none, and the button is off and says so. The block goes with a message as any quoted block
 * does, checked again at the send: nothing is sent here. A row opens its file at the line, read-only.
 */
@Service(Service.Level.PROJECT)
internal class UsagesShown(private val project: Project) : com.intellij.openapi.Disposable {
  @Volatile var result: UsageResult? = null
    private set
  private var ownRoot: String? = null
  private var owner: Owner? = null
  private var ofProject: String? = null
  private var panel: UsagesPanel? = null

  /** What `Add to message` last put into a box, as its length and the thread: for a dev command. Never the text. */
  @Volatile var added: Pair<String, Int>? = null

  /** What the button last said when it was off: for a dev command. */
  @Volatile var off: String? = null

  init {
    // The thread in front decides whether the list can be added: asked again whenever another tab comes to the front.
    project.messageBus.connect(this).subscribe(com.intellij.openapi.fileEditor.FileEditorManagerListener.FILE_EDITOR_MANAGER, object : com.intellij.openapi.fileEditor.FileEditorManagerListener {
      override fun selectionChanged(event: com.intellij.openapi.fileEditor.FileEditorManagerEvent) {
        // The windows follow the tab by a moment.
        com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater({ if (!project.isDisposed) button() }, ModalityState.any())
      }
    })
  }

  override fun dispose() {}

  /** How the last press on a row ended, in one word: for a dev command. */
  @Volatile var opened: String = ""

  private fun say(line: String, why: String) {
    opened = why
    JBPopupFactory.getInstance().createMessage(line).showInFocusCenter()
  }

  /** On the UI thread: where the list would go now. Reads what is kept in memory. */
  internal fun target(): UsagesAdd {
    val of = ofProject ?: return UsagesAdd.Off(ADD_TO_MESSAGE_NO_LIST)
    val front = project.service<j3.ui.ThreadsController>().frontNow()?.threadId?.let { j3.sessions.ThreadSessions.getInstance().store.get(it) }
    return usagesAdd(of, front)
  }

  /** On the UI thread: the button says whether the list can be added now. */
  private fun button() {
    val off = (target() as? UsagesAdd.Off)?.tip
    this.off = off
    panel?.addOff = off
  }

  /** On the UI thread: the panel of the window, made once. */
  fun panel(): UsagesPanel = panel ?: UsagesPanel(appLook(), onOpen = { hit ->
    val nav = CodeNav.of(project)
    val ui = Dispatchers.EDT + ModalityState.any().asContextElement()
    // Found again where it stands now, off the UI thread: the file may have been written since the search.
    nav.scope.launch(Dispatchers.Default) {
      val line = if (j3.code.pluginLanguage(hit.relative)) pluginHitLine(nav, hit) else nav.engine.hitLine(hit)
      val root = nav.roots().firstOrNull { it.root == hit.root }
      withContext(ui) {
        if (project.isDisposed) return@withContext
        // A folder that was detached says so; a line that the disk no longer holds opens nothing.
        val gone = result?.let { noLongerIn(it.name, hit.relative) } ?: USAGE_GONE
        if (root == null) return@withContext say(openRefusal(RootNow.DETACHED, hit.root) ?: gone, "detached")
        if (line == null) return@withContext say(gone, "gone")
        // Through the same checks as a reading, and the line is found again in the text the tab holds.
        val said = openChecked(project, nav, hit.root, hit.relative, Owner(owner?.threadId ?: root.threadId, root.project, hit.root), gone) { text -> lineOfHit(text, hit) }
        if (said == null) opened = "open" else say(said.line, if (said.opened) "top" else said.why)
      }
    }
  }, onAddToMessage = ::addToMessage, scroll = { JBScrollPane(it) }).also { made ->
    panel = made
    result?.let { made.show(it, ownRoot) }
    button()
  }

  /**
   * `Add to message`: the list as a quoted block into the box of the thread in front, when it is of the list's
   * project; unsent. Else said why not. On the UI thread: which thread is in front, and of which project, is asked
   * again in the step that puts the block into the box ([putUsages]).
   */
  fun addToMessage(text: String) {
    val found = result ?: return
    val of = ofProject ?: return
    val store = j3.sessions.ThreadSessions.getInstance().store
    val front = { project.service<j3.ui.ThreadsController>().frontNow()?.threadId?.let { store.get(it) } }
    when (val put = putUsages(j3.sessions.ThreadQuotes.shared, of, front, j3.code.usagesTitle(found), text, java.util.UUID.randomUUID().toString())) {
      is UsagesPut.Off -> {
        button()
        off = put.tip
        JBPopupFactory.getInstance().createMessage(put.tip).showInFocusCenter()
      }
      UsagesPut.Full -> JBPopupFactory.getInstance().createMessage(j3.ui.chat.QUOTE_NOT_TAKEN).showInFocusCenter()
      is UsagesPut.Added -> {
        project.service<j3.ui.ThreadsController>().actions.open(put.threadId)
        added = put.threadId to text.length
      }
    }
  }

  /** On the UI thread: shows [found], searched in the project [ofProject] from a file of [from], and brings the window up. */
  fun show(found: UsageResult, root: String, from: Owner?, ofProject: String) {
    result = found
    ownRoot = root
    owner = from
    this.ofProject = ofProject
    button()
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
internal fun findUsages(project: Project, editor: Editor, file: NavWhere, offset: Int): Job {
  val nav = CodeNav.of(project)
  val text = editor.document.immutableCharSequence.toString()
  val from = file.owner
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
        project.service<UsagesShown>().show(answer.result, answer.ownRoot, from, answer.project)
      }
      is UsagesAnswer.Choose -> {
        NavShown.last = "choose ${answer.found.targets.size} of ${answer.found.total}"
        if (editor.isDisposed) return
        var popup: JBPopup? = null
        val content = candidatesContent(answer.found, answer.ownRoot, appLook(), onOpen = { target: Target ->
          popup?.cancel()
          nav.scope.launch(Dispatchers.Default) {
            val of = if (j3.code.pluginLanguage(target.relative)) PluginNav.of(project).usagesOf(target, answer.ownRoot) else nav.engine.usagesOf(target, answer.ownRoot)
            withContext(ui) { shown(of) }
          }
        }, onCancel = { popup?.cancel() })
        popup = showNavPopup(editor, content, null, focus = true)
      }
    }
  }
  return nav.scope.launch(Dispatchers.Default) {
    val answer = if (j3.code.pluginLanguage(file.path)) PluginNav.of(project).usagesAt(file.path, offset) else nav.engine.usagesAt(file.path, text, offset)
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

/**
 * The line [hit] stands on now in a file of a plugin language, read from the disk of its root: such a root may have
 * no index of j3's. Null when the file is gone, is a link, is too large, or the root is no root now.
 */
internal fun pluginHitLine(nav: CodeNav, hit: j3.code.UsageHit): Int? {
  if (nav.roots().none { it.root == hit.root }) return null
  val file = java.nio.file.Path.of(hit.root, hit.relative)
  val text = try {
    if (!java.nio.file.Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS) || java.nio.file.Files.size(file) > NAV_TEXT_MAX) return null
    java.nio.file.Files.readString(file)
  }
  catch (_: Exception) { return null }
  return lineOfHit(text, hit)
}
