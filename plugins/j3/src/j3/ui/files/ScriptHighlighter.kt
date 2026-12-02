package j3.ui.files

import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.EditorHighlighterProvider
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile

/**
 * The colours of a file the platform takes for plain text although its language can be told: a script with a
 * shebang and no extension (`deploy`, `#!/usr/bin/env bash`), and the names the grammars give as patterns only
 * (`Dockerfile.dev`, `.env.local`): see [j3.ui.chat.languageFileOf]. Such a file is coloured as a file of that
 * language is, in a tab and in a diff alike; any other plain text is drawn as the platform draws it.
 *
 * The first line is taken from the file's document when it is open, or from the text of a file that is no file on
 * a disk; else, off the UI thread only, from the file's first bytes. On the UI thread nothing is read from a disk:
 * such a file stays plain until its highlighter is made again.
 */
internal class ScriptHighlighterProvider : EditorHighlighterProvider {
  override fun getEditorHighlighter(project: Project?, fileType: FileType, virtualFile: VirtualFile?, colors: EditorColorsScheme): EditorHighlighter {
    val stands = virtualFile?.let { file -> j3.ui.chat.languageFileOf(file.name, firstLine(file)) }?.takeIf { it != virtualFile.name }
    if (stands != null) return EditorHighlighterFactory.getInstance().createEditorHighlighter(colors, stands, project)
    // As the platform does for a type with no highlighter of its own.
    return EditorHighlighterFactory.getInstance().createEditorHighlighter(SyntaxHighlighterFactory.getSyntaxHighlighter(fileType, project, virtualFile), colors)
  }

  private fun firstLine(file: VirtualFile): String? {
    val text = FileDocumentManager.getInstance().getCachedDocument(file)?.immutableCharSequence ?: (file as? LightVirtualFile)?.content
    if (text != null) return j3.ui.chat.firstLineOf(text)
    if (com.intellij.openapi.application.ApplicationManager.getApplication().isDispatchThread || !file.isValid || file.isDirectory) return null
    val bytes = try {
      file.inputStream.use { it.readNBytes(SHEBANG_BYTES) }
    }
    catch (_: java.io.IOException) {
      return null
    }
    return j3.ui.chat.firstLineOf(String(bytes, Charsets.UTF_8))
  }

  private companion object {
    /** As much of a file as a shebang is read from. */
    const val SHEBANG_BYTES = 256
  }
}
