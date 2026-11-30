package j3.ui.diff

import com.intellij.diff.DiffContext
import com.intellij.diff.DiffExtension
import com.intellij.diff.EditorDiffViewer
import com.intellij.diff.FrameDiffTool
import com.intellij.diff.contents.DocumentContent
import com.intellij.diff.requests.ContentDiffRequest
import com.intellij.diff.requests.DiffRequest
import com.intellij.diff.util.DiffUtil
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.FileTypes
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.testFramework.LightVirtualFile

/**
 * What the code of the file at [path] is coloured by, in a file tab, in a diff of Changes and in a diff of the Git
 * log alike: the name of the file, without its folders. The platform tells the language from that name, for a
 * language it colours by a grammar only from a file of that name ([highlightFile]). Empty for a path that names no file.
 */
fun highlightAs(path: String): String =
  // A path as Windows writes it, told by its drive: there the other sign parts the folders. Anywhere else it is a sign of a name.
  if (WINDOWS_PATH.containsMatchIn(path) && '/' !in path) path.substringAfterLast('\\') else path.substringAfterLast('/')

private val WINDOWS_PATH = Regex("^[A-Za-z]:\\\\")

/**
 * Whether a side of a diff is given a name to be coloured by: only one with no file to be coloured by
 * ([highlightFile]), whose type says nothing ([typed] is false), and that is only read. A side that is [writable]
 * is left alone: the stand-in file is read-only, and would take the writing from it.
 */
fun namesSide(highlightFile: Boolean, typed: Boolean, writable: Boolean): Boolean = !highlightFile && !typed && !writable

/** Whether [type] says nothing about how a text is coloured: none, plain text, or a type nobody knows. */
private fun saysNothing(type: FileType?): Boolean = type == null || type == FileTypes.PLAIN_TEXT || type == UnknownFileType.INSTANCE

/**
 * The type the platform tells for a file named [name], asked with a file as [highlightFile] makes it; null when
 * that says nothing, or the content is not text.
 */
internal fun typeByFile(name: String): FileType? {
  if (name.isEmpty()) return null
  return FileTypeManager.getInstance().getFileTypeByFile(highlightFile(name)).takeIf { !saysNothing(it) && !it.isBinary }
}

/** The file that stands for a side of a diff which had none, so that the side has a name to be coloured by. Never on disk, never written. */
private class DiffSideFile(name: String, text: CharSequence) : LightVirtualFile(name, null, text)

/**
 * The name a side of a diff is to be coloured by, when j3 gives it one ([namesSide]); null for a side that is left
 * as it is: one that has a file to be coloured by, as the sides of j3's own diffs have, or a type that says
 * something, or that can be written in. Reads nothing from a disk.
 */
internal fun nameToColourBy(content: DocumentContent): String? {
  val had = FileDocumentManager.getInstance().getFile(content.document)
  // Only the type a stand-in file was given is looked at: asking a file for its type tells it from its name, which
  // may wait for the grammars to be read, and this runs on the UI thread. A stand-in that was given no type is
  // told by the platform itself, from its name.
  val typed = !saysNothing(content.contentType) || (had != null && (had !is LightVirtualFile || had.assignedFileType.let { it == null || !saysNothing(it) }))
  if (!namesSide(content.highlightFile?.isValid == true, typed, content.document.isWritable)) return null
  return highlightAs(had?.name ?: content.getUserData(com.intellij.diff.util.DiffUserDataKeysEx.FILE_NAME) ?: return null).takeIf { it.isNotEmpty() }
}

/**
 * Gives the text of a side of a diff that j3 did not make itself the colours of its file's name. The platform makes
 * such a side from the path of a file as it was in a commit: with no file of that path at hand it tells the type
 * from the name alone, which for every language coloured by a grammar is no type. A text of no type gets no file
 * to stand for it either, and the side is drawn plain. The Git log, the files of a commit, a comparison of
 * branches and the preview of a push all come this way. Here the side gets a stand-in file of the [name] it is to
 * be coloured by, of the [type] a file of that name has ([typeByFile]), or the one it has gets that type; the
 * platform then colours it by that file, in every viewer. Returns whether the side was named. On the UI thread.
 */
internal fun colourAs(content: DocumentContent, name: String, type: FileType): Boolean {
  // Asked again: the side may have changed while the type was told.
  if (nameToColourBy(content) != name) return false
  val had = FileDocumentManager.getInstance().getFile(content.document)
  if (had is LightVirtualFile) {
    had.fileType = type
    return true
  }
  val file = DiffSideFile(name, content.document.immutableCharSequence)
  file.fileType = type
  file.isWritable = false
  return bind(content.document, file)
}

/** [colourAs] in one step, the type told here: for a dev command that looks at one side. Not for a diff on screen: telling the type may wait. */
internal fun colourByName(content: DocumentContent): Boolean {
  val name = nameToColourBy(content) ?: return false
  return colourAs(content, name, typeByFile(name) ?: return false)
}

/**
 * Makes [file] the file of [document], as the platform does for a text it made no file for. The platform's own way
 * of saying so, for files that are on no disk only, is in a module j3 is not built against: it is called by its
 * name. False when it could not be called: the side then stays plain, as it was.
 */
private fun bind(document: com.intellij.openapi.editor.Document, file: LightVirtualFile): Boolean = try {
  Class.forName("com.intellij.openapi.fileEditor.impl.FileDocumentManagerBase")
    .getMethod("registerDocument", com.intellij.openapi.editor.Document::class.java, com.intellij.openapi.vfs.VirtualFile::class.java)
    .invoke(null, document, file)
  true
}
catch (_: ReflectiveOperationException) {
  false
}
catch (_: LinkageError) {
  false
}

/**
 * Every diff of the j3 window is coloured as a file tab of the same name is: see [colourAs]. The type of a name is
 * told off the UI thread, since telling it may wait for the grammars to be read, and the side is named when it is known.
 */
internal class DiffColoursExtension : DiffExtension() {
  override fun onViewerCreated(viewer: FrameDiffTool.DiffViewer, context: DiffContext, request: DiffRequest) {
    val contents = (request as? ContentDiffRequest)?.contents?.filterIsInstance<DocumentContent>().orEmpty()
    val named = contents.mapNotNull { content -> nameToColourBy(content)?.let { content to it } }
    if (named.isEmpty()) return
    com.intellij.openapi.application.ReadAction.nonBlocking<List<Triple<DocumentContent, String, FileType>>> {
      named.mapNotNull { (content, name) -> typeByFile(name)?.let { Triple(content, name, it) } }
    }.expireWith(viewer).finishOnUiThread(com.intellij.openapi.application.ModalityState.any()) { typed ->
      var again = false
      val editors = (viewer as? EditorDiffViewer)?.editors.orEmpty()
      for ((content, name, type) in typed) {
        if (!colourAs(content, name, type)) continue
        // An editor that shows the side itself was given its colours when it was made: it gets them again. A viewer
        // that draws both sides in one text takes them from the sides when it compares: it compares again.
        var shownAsItIs = false
        for (editor in editors) {
          val shown: com.intellij.openapi.editor.Editor = editor
          if (shown.document === content.document && shown is EditorEx) {
            DiffUtil.setEditorHighlighter(context.project, shown, content)
            shownAsItIs = true
          }
        }
        if (!shownAsItIs) again = true
      }
      if (again) (viewer as? com.intellij.diff.tools.util.base.DiffViewerBase)?.scheduleRediff()
    }.submit(com.intellij.util.concurrency.AppExecutorUtil.getAppExecutorService())
  }
}

private const val LOG_DIFF = "Repository Diff"
private val HASH = Regex("[0-9a-fA-F]{7,64}")

/**
 * The title of the tab of a diff that the Git log opened, in j3's words for a diff tab: `Commit 1a2b3c4 · Parser.go`
 * for the platform's `Repository Diff: Parser.go`, with the first seven signs of the [revision] the right side is of
 * when it is a commit's, and `Commit · Parser.go` without. Null for a tab of any other name: it keeps its own.
 */
fun logDiffTitle(platformName: String, revision: String?): String? {
  if (platformName != LOG_DIFF && !platformName.startsWith("$LOG_DIFF:")) return null
  val file = platformName.removePrefix(LOG_DIFF).removePrefix(":").trim()
  val commit = listOfNotNull("Commit", revision?.trim()?.takeIf { HASH.matches(it) }?.take(7)?.lowercase()).joinToString(" ")
  return if (file.isEmpty()) commit else "$commit · $file"
}

/** Names the tab of a diff the Git log opened as j3 names its own diff tabs ([logDiffTitle]). Reads what the tab holds, and nothing else. */
internal class LogDiffTitleProvider : com.intellij.openapi.fileEditor.impl.EditorTabTitleProvider, com.intellij.openapi.project.DumbAware {
  override fun getEditorTabTitle(project: com.intellij.openapi.project.Project, file: com.intellij.openapi.vfs.VirtualFile): String? {
    if (file !is com.intellij.diff.editor.DiffVirtualFileWithTabName || !j3.workspace.J3Workspace.isWorkspace(project)) return null
    val editors = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).getEditorList(file)
    val name = file.getEditorTabName(project, editors) ?: return null
    if (!name.startsWith(LOG_DIFF)) return null
    val request = editors.filterIsInstance<com.intellij.diff.editor.DiffEditorViewerFileEditor>().map { it.editorViewer }
      .filterIsInstance<com.intellij.diff.impl.DiffRequestProcessor>().firstOrNull()?.activeRequest as? ContentDiffRequest
    val revision = request?.contents?.lastOrNull()?.getUserData(com.intellij.diff.DiffVcsDataKeys.REVISION_INFO)?.second?.asString()
    return logDiffTitle(name, revision)
  }
}
