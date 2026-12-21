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

/** How often a Codex tab looks after its command's end: what is kept can still change, seldom. */
private const val OUTPUT_TAB_ENDED_MS = 5_000L

/** The most bytes of one line that a tab keeps: far more than a fold's, still bounded. */
private const val TAB_LINE_MAX = 1024 * 1024

/** The line above what is kept of a Codex command's output: j3 keeps only its last part. */
internal val CODEX_KEPT_HEAD: String get() = j3.ui.details.detailsText("live.tab.codexKept")

/** The name of the output tab of [command]: its first line cut at 40 characters, then ` · output`. */
internal fun outputTabName(command: String): String {
  val line = j3.threads.plainLine(command.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty())
  val cut = if (line.length > TAB_COMMAND_MAX) line.take(TAB_COMMAND_MAX - 1) + "…" else line
  return j3.ui.details.detailsText("live.tab.name").format(cut)
}

/** Whether the tab keeps the view at the end when text is added: the caret is at the end; a user who moved up is not followed. */
internal fun followsEnd(caret: Int, length: Int): Boolean = caret >= length

/**
 * What a tab of a command's output gets each tick: the text added since the last tick, read in bounded steps by an
 * [OutputFollow] that keeps all; [restarted] when the file was replaced (the tab starts again). [done] once the
 * command ended and the file was read to its end: the tab reads no more.
 */
internal class OutputFeed(private val follow: OutputFollow) {
  var done: Boolean = false
    private set

  /**
   * One tick: the text added, or null for none. [ended]: the command had its end before this tick. One bounded read
   * (64 KB) a tick, also after the end, until the end of the file; then its last line with no line break. A file that cannot be read after the end is not read again. Reads files: not for the UI thread.
   */
  fun next(ended: Boolean): Pair<String, Boolean>? {
    if (done) return null
    var restarted = false
    var unreadable = false
    when (follow.step()) {
      FollowRead.Restarted -> restarted = true
      FollowRead.Unreadable -> unreadable = true
      FollowRead.Read -> {}
    }
    // What was read goes to the tab and is not kept here as well.
    var added = follow.all.toString()
    follow.all.setLength(0)
    if (ended && (unreadable || follow.atEnd)) {
      done = true
      if (!unreadable) added += follow.partLine()
    }
    return if (added.isEmpty() && !restarted) null else added to restarted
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
  /** The tab of each entry, by its thread and its key: two threads can have entries of the same key. */
  private val open = HashMap<Pair<String, String>, LightVirtualFile>()

  /** Shows the output of [entry] of [session]: its tab, made once. */
  fun show(entry: LiveEntry, session: ThreadSession) {
    val manager = FileEditorManager.getInstance(project)
    // The tabs that were closed are forgotten.
    open.values.removeIf { !manager.isFileOpen(it) }
    val tab = session.threadId to entry.key
    open[tab]?.let {
      manager.openFile(it, true)
      return
    }
    val file = LightVirtualFile(outputTabName(entry.command), "").apply { isWritable = false }
    open[tab] = file
    manager.openFile(file, true)
    val document = FileDocumentManager.getInstance().getDocument(file) ?: return
    document.setReadOnly(true)
    if (entry.provider == LiveProvider.CODEX) {
      val kept = session.codexTails.watch(entry.key)
      scope.launch {
        // Held while the tab is open, let go when it shuts; read while it is shown.
        try {
          var last: TailRead? = null
          while (manager.isFileOpenAsync(file)) {
            // Read before the value: what is kept after the end is the last there is.
            val ended = session.liveWork.value.entries.none { it.key == entry.key && it.state.live }
            val now = kept.value
            if (now != last && manager.isFileShownAsync(file)) {
              last = now
              val text = CODEX_KEPT_HEAD + "\n\n" + ((now as? TailRead.Text)?.text.orEmpty())
              withContext(Dispatchers.EDT) { replace(file, document, text) }
            }
            // After the end the agent may still send the last of the output: read on, but seldom.
            delay(if (ended) OUTPUT_TAB_ENDED_MS else OUTPUT_TAB_READ_MS)
          }
        }
        finally {
          session.codexTails.release(entry.key)
        }
      }
      return
    }
    val feed = OutputFeed(OutputFollow(entry.outputPath, entry.taskId, entry.owner.sessionId, keep = -1, lineMax = TAB_LINE_MAX))
    scope.launch {
      while (manager.isFileOpenAsync(file)) {
        // Read only while the tab is shown, in front in some split.
        if (manager.isFileShownAsync(file)) {
          val ended = session.liveWork.value.entries.firstOrNull { it.key == entry.key }?.state?.live != true
          val added = withContext(Dispatchers.IO) { feed.next(ended) }
          if (added != null) withContext(Dispatchers.EDT) {
            if (added.second) replace(file, document, j3.ui.details.detailsText("live.restarted") + "\n")
            append(file, document, added.first)
          }
          if (feed.done) break
        }
        delay(OUTPUT_TAB_READ_MS)
      }
    }
  }

  private suspend fun FileEditorManager.isFileOpenAsync(file: LightVirtualFile): Boolean = withContext(Dispatchers.EDT) { isFileOpen(file) }

  private suspend fun FileEditorManager.isFileShownAsync(file: LightVirtualFile): Boolean = withContext(Dispatchers.EDT) { file in selectedFiles }

  private fun editors(file: LightVirtualFile) = FileEditorManager.getInstance(project).getEditors(file).filterIsInstance<TextEditor>().map { it.editor }

  /** Adds [text] at the end of [document]; the editors whose caret was at the end keep the view at the end. On the UI thread. */
  private fun append(file: LightVirtualFile, document: Document, text: String) {
    val following = editors(file).filter { followsEnd(it.caretModel.offset, document.textLength) }
    runWriteAction {
      document.setReadOnly(false)
      try { document.insertString(document.textLength, text) } finally { document.setReadOnly(true) }
    }
    toEnd(following, document)
  }

  /** Puts [text] in place of [document]'s; an editor at the end stays at the end, the others keep their place. On the UI thread. */
  private fun replace(file: LightVirtualFile, document: Document, text: String) {
    val editors = editors(file)
    val following = editors.filter { followsEnd(it.caretModel.offset, document.textLength) }
    val kept = editors.filter { it !in following }.associateWith { it.caretModel.offset to it.scrollingModel.verticalScrollOffset }
    runWriteAction {
      document.setReadOnly(false)
      try { document.setText(text) } finally { document.setReadOnly(true) }
    }
    for ((editor, place) in kept) {
      editor.caretModel.moveToOffset(minOf(place.first, document.textLength))
      editor.scrollingModel.scrollVertically(place.second)
    }
    toEnd(following, document)
  }

  private fun toEnd(editors: List<com.intellij.openapi.editor.Editor>, document: Document) {
    for (editor in editors) {
      editor.caretModel.moveToOffset(document.textLength)
      editor.scrollingModel.scrollToCaret(com.intellij.openapi.editor.ScrollType.MAKE_VISIBLE)
    }
  }

  companion object {
    fun getInstance(project: Project): OutputTabs = project.service()
  }
}
