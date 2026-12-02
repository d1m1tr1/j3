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
import j3.code.ui.structureContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The structure of the file of [editor] as a popup over its tab: what ⌘F12 does. Parsed off the UI thread; a row moves the caret to its line. */
internal fun showStructure(project: Project, editor: Editor, file: NavWhere): Job {
  val nav = CodeNav.of(project)
  val text = editor.document.immutableCharSequence.toString()
  val line = editor.caretModel.logicalPosition.line + 1
  return nav.scope.launch(Dispatchers.Default) {
    val rows = if (j3.code.pluginLanguage(file.path)) PluginNav.of(project).structure(file.path) else nav.engine.structure(file.path, text)
    withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      if (rows == null || editor.isDisposed) {
        NavShown.last = "nothing"
        return@withContext
      }
      NavShown.last = "structure ${rows.size}"
      var popup: JBPopup? = null
      val content = structureContent(file.name, rows, line, appLook(), onGo = { row ->
        popup?.cancel()
        // The row is found again in the text the tab holds now, which may have been written since the list was made.
        if (!editor.isDisposed) {
          val document = editor.document
          val stamp = document.modificationStamp
          val now = document.immutableCharSequence.toString()
          nav.scope.launch(Dispatchers.Default) {
            // A plugin's structure is of the file as the platform holds it, which is the text of the tab.
            val again = (if (j3.code.pluginLanguage(file.path)) PluginNav.of(project).structure(file.path) else nav.engine.structure(file.path, now))?.let { outlineRowAgain(it, row) }
            withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
              if (editor.isDisposed) return@withContext
              val at = if (document.modificationStamp == stamp) caretLineFor(again?.line, document.lineCount) else null
              editor.caretModel.moveToLogicalPosition(LogicalPosition(at ?: 0, 0))
              editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
              NavShown.last = if (at == null) "structure gone" else "structure line=${at + 1}"
              if (at == null) sayAt(editor, listOf(j3.code.ui.Part(noLongerIn(row.name, file.name))), null)
            }
          }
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

