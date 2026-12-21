package j3.ui.files

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.Project
import com.intellij.testFramework.LightVirtualFile
import j3.sessions.FollowRead
import j3.sessions.LiveEntry
import j3.sessions.LiveProvider
import j3.sessions.OutputFollow
import j3.sessions.TailRead
import j3.sessions.ThreadSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The most characters of a command in the name of its output tab. */
private const val TAB_COMMAND_MAX = 40

/** How often an open output tab reads on, in milliseconds. */
internal const val OUTPUT_TAB_READ_MS = 1_000L

/** The most bounded reads of one tick after the command's end: a large file is caught up with over a few ticks. */
private const val OUTPUT_TAB_STEPS = 16

/** The line above what is kept of a Codex command's output: j3 keeps only its last part. */
internal const val CODEX_KEPT_HEAD = "Only the last part of the output is kept."

/** The name of the output tab of [command]: its first line cut at 40 characters, then ` · output`. */
internal fun outputTabName(command: String): String {
  val line = j3.threads.plainLine(command.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty())
  val cut = if (line.length > TAB_COMMAND_MAX) line.take(TAB_COMMAND_MAX - 1) + "…" else line
  return "$cut · output"
}

/** Whether the tab keeps the view at the end when text is added: the caret is at the end (the rule of FOLLOWS_NEWEST). */
internal fun followsEnd(caret: Int, length: Int): Boolean = caret >= length

/**
 * What a tab of a command's output gets each tick: the text added since the last tick, read in bounded steps by an
 * [OutputFollow] that keeps all; [restarted] when the file was replaced (the tab starts again). [done] once the
 * command ended and the file was read to its end: the tab reads no more.
 */
internal class OutputFeed(private val follow: OutputFollow) {
  private var given = 0
  var done: Boolean = false
    private set

  /** One tick: the text added, or null for none. [ended]: the command has its end. Reads files: not for the UI thread. */
  fun next(ended: Boolean): Pair<String, Boolean>? {
    if (done) return null
    var restarted = false
    // While the command lives one bounded read a tick; after its end, a few, until the end of the file.
    for (i in 0 until if (ended) OUTPUT_TAB_STEPS else 1) {
      val read = follow.step()
      if (read == FollowRead.Restarted) { restarted = true; given = 0 }
      if (read == FollowRead.Unreadable || follow.atEnd) break
    }
    if (ended && follow.atEnd) done = true
    val all = follow.all
    if (all.length == given && !restarted) return null
    val added = all.substring(given)
    given = all.length
    return added to restarted
  }
}

/**
 * The editor tabs of whole outputs (#79 Call 12): one read-only tab per entry, named `<command> · output`. While it
 * is open and its command lives, it adds what the command wrote each second; it keeps the view at the end while the
 * caret is there, and stops following when the user moves up. A second Show all focuses the tab it has. A Codex
 * command's tab shows what j3 keeps, under [CODEX_KEPT_HEAD].
 */
@Service(Service.Level.PROJECT)
internal class OutputTabs(private val project: Project, private val scope: CoroutineScope) {
  private val open = HashMap<String, LightVirtualFile>()

  /** Shows the output of [entry] of [session]: its tab, made once. */
  fun show(entry: LiveEntry, session: ThreadSession) {
    val manager = FileEditorManager.getInstance(project)
    open[entry.key]?.takeIf { manager.isFileOpen(it) }?.let {
      manager.openFile(it, true)
      return
    }
    val file = LightVirtualFile(outputTabName(entry.command), "").apply { isWritable = false }
    open[entry.key] = file
    manager.openFile(file, true)
    val document = FileDocumentManager.getInstance().getDocument(file) ?: return
    document.setReadOnly(true)
    if (entry.provider == LiveProvider.CODEX) {
      scope.launch {
        session.codexTails.watch(entry.key).collect { kept ->
          if (!manager.isFileOpen(file)) return@collect
          val text = CODEX_KEPT_HEAD + "\n\n" + ((kept as? TailRead.Text)?.text.orEmpty())
          withContext(Dispatchers.EDT) { replace(document, text) }
        }
      }
      return
    }
    val feed = OutputFeed(OutputFollow(entry.outputPath, entry.taskId, entry.owner.sessionId, keep = -1))
    scope.launch {
      while (manager.isFileOpenAsync(file)) {
        val ended = session.liveWork.value.entries.firstOrNull { it.key == entry.key }?.state?.live != true
        val added = withContext(Dispatchers.IO) { feed.next(ended) }
        if (added != null) withContext(Dispatchers.EDT) {
          if (added.second) replace(document, "")
          append(file, document, added.first)
        }
        if (feed.done) break
        delay(OUTPUT_TAB_READ_MS)
      }
    }
  }

  private suspend fun FileEditorManager.isFileOpenAsync(file: LightVirtualFile): Boolean = withContext(Dispatchers.EDT) { isFileOpen(file) }

  /** Adds [text] at the end of [document]; the editors whose caret was at the end keep the view at the end. On the UI thread. */
  private fun append(file: LightVirtualFile, document: Document, text: String) {
    val editors = FileEditorManager.getInstance(project).getEditors(file).filterIsInstance<TextEditor>().map { it.editor }
    val following = editors.filter { followsEnd(it.caretModel.offset, document.textLength) }
    runWriteAction {
      document.setReadOnly(false)
      try { document.insertString(document.textLength, text) } finally { document.setReadOnly(true) }
    }
    for (editor in following) {
      editor.caretModel.moveToOffset(document.textLength)
      editor.scrollingModel.scrollToCaret(com.intellij.openapi.editor.ScrollType.MAKE_VISIBLE)
    }
  }

  private fun replace(document: Document, text: String) = runWriteAction {
    document.setReadOnly(false)
    try { document.setText(text) } finally { document.setReadOnly(true) }
  }

  companion object {
    fun getInstance(project: Project): OutputTabs = project.service()
  }
}
