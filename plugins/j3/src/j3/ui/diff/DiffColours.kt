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
fun highlightAs(path: String): String = path.substringAfterLast('/').substringAfterLast('\\')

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
 * Gives the text of a side of a diff that j3 did not make itself the colours of its file's name. The platform makes
 * such a side from the path of a file as it was in a commit: with no file of that path at hand it tells the type
 * from the name alone, which for every language coloured by a grammar is no type. A text of no type gets no file
 * to stand for it either, and the side is drawn plain. The Git log, the files of a commit, a comparison of
 * branches and the preview of a push all come this way. Here the side gets a stand-in file of its name, or the one
 * it has gets the type a file of that name has; the platform then colours it by that file, in every viewer.
 *
 * A side that has a file to be coloured by, as the sides of j3's own diffs have, or a type that says something, is
 * left as it is. Returns whether the side was named. On the UI thread.
 */
internal fun colourByName(content: DocumentContent): Boolean {
  if (content.highlightFile?.isValid == true || !saysNothing(content.contentType)) return false
  val had = FileDocumentManager.getInstance().getFile(content.document)
  if (had != null && (had !is LightVirtualFile || !saysNothing(had.fileType))) return false
  val name = highlightAs(had?.name ?: content.getUserData(com.intellij.diff.util.DiffUserDataKeysEx.FILE_NAME) ?: return false)
  val type = typeByFile(name) ?: return false
  if (had is LightVirtualFile) {
    had.fileType = type
    return true
  }
  val file = DiffSideFile(name, content.document.immutableCharSequence)
  file.isWritable = false
  return bind(content.document, file)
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

/** Every diff of the j3 window is coloured as a file tab of the same name is: see [colourByName]. */
internal class DiffColoursExtension : DiffExtension() {
  override fun onViewerCreated(viewer: FrameDiffTool.DiffViewer, context: DiffContext, request: DiffRequest) {
    val contents = (request as? ContentDiffRequest)?.contents?.filterIsInstance<DocumentContent>().orEmpty()
    val editors = (viewer as? EditorDiffViewer)?.editors.orEmpty()
    for (content in contents) {
      if (!colourByName(content)) continue
      // An editor that shows the side itself was given its colours when it was made: it gets them again. A viewer
      // that draws both sides in one text asks the sides each time it compares, which it has not done yet.
      for (editor in editors) {
        val shown: com.intellij.openapi.editor.Editor = editor
        if (shown.document === content.document && shown is EditorEx) DiffUtil.setEditorHighlighter(context.project, shown, content)
      }
    }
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
