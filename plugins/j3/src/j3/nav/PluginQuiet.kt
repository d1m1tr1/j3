package j3.nav

import com.intellij.codeInsight.daemon.ProblemHighlightFilter
import com.intellij.psi.PsiFile

/**
 * Plan ruling 12: in the j3 window a file of Java, Kotlin or Python is read, not worked on. The platform runs none
 * of its passes over such a file: no errors (with no build tool every library name would be red), no warnings, no
 * inspections, no hints in the text. The colours of its words stay: they come from the file's lexer.
 */
internal class PluginQuiet : ProblemHighlightFilter() {
  override fun shouldHighlight(psiFile: PsiFile): Boolean =
    !(j3.code.pluginLanguage(psiFile.name) && j3.workspace.J3Workspace.isWorkspace(psiFile.project))
}

/**
 * The corner of a tab of such a file: the platform's widget of its checks would say `OFF` there. A file of Java,
 * Kotlin or Python in the j3 window gets a light with no widget, as a file j3 reads in any other language has none.
 */
internal class PluginLight : com.intellij.codeInsight.daemon.impl.TrafficLightRendererContributor {
  override fun createRenderer(editor: com.intellij.openapi.editor.Editor, psiFile: PsiFile?): com.intellij.codeInsight.daemon.impl.TrafficLightRenderer? {
    val project = editor.project ?: return null
    if (psiFile == null || !j3.code.pluginLanguage(psiFile.name) || !j3.workspace.J3Workspace.isWorkspace(project)) return null
    // Its small icon goes too, once the light is on the tab: the light is set right after this returns.
    com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater({
      if (!editor.isDisposed) (editor.markupModel as? com.intellij.openapi.editor.ex.EditorMarkupModel)?.setTrafficLightIconVisible(false)
    }, com.intellij.openapi.application.ModalityState.any())
    return QuietLight(project, editor)
  }
}

private class QuietLight(project: com.intellij.openapi.project.Project, editor: com.intellij.openapi.editor.Editor) :
  com.intellij.codeInsight.daemon.impl.TrafficLightRenderer(project, editor) {
  override fun createUIController(): com.intellij.openapi.editor.markup.UIController = com.intellij.openapi.editor.markup.UIController.EMPTY
}
