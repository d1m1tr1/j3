package j3.nav

import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.vfs.VirtualFile
import j3.code.ui.structureContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The structure of the file of [editor] as a popup over its tab: what ⌘F12 does. Parsed off the UI thread; a row moves the caret to its line. */
internal fun showStructure(project: Project, editor: Editor, file: VirtualFile): Job {
  val nav = CodeNav.of(project)
  val text = editor.document.immutableCharSequence.toString()
  val line = editor.caretModel.logicalPosition.line + 1
  return nav.scope.launch(Dispatchers.Default) {
    val rows = nav.engine.structure(file.path, text)
    withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      if (rows == null || editor.isDisposed) {
        NavShown.last = "nothing"
        return@withContext
      }
      NavShown.last = "structure ${rows.size}"
      var popup: JBPopup? = null
      val content = structureContent(file.name, rows, line, appLook(), onGo = { row ->
        popup?.cancel()
        caretLineFor(row.line, editor.document.lineCount)?.let {
          editor.caretModel.moveToLogicalPosition(LogicalPosition(it, 0))
          editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
        }
      }, onCancel = { popup?.cancel() })
      popup = showNavPopup(editor, content, null, focus = true)
    }
  }
}

/** ⌘F12: the structure of the file in front. */
internal class FileStructureAction : NavAction() {
  override fun actionPerformed(e: AnActionEvent) {
    val (editor, file) = navPlace(e.dataContext) ?: return
    showStructure(e.project ?: return, editor, file)
  }
}

