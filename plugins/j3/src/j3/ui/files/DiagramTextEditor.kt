package j3.ui.files

import com.intellij.diff.util.FileEditorBase
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import com.intellij.util.ui.UIUtil
import j3.diagram.BODY_SIZE
import j3.diagram.DiagramLanguage
import j3.diagram.FILE_TOO_LARGE
import j3.diagram.fileTooLarge
import j3.ui.chat.DiagramKey
import j3.ui.chat.Diagrams
import j3.ui.kit.KitColor
import j3.ui.kit.kitType
import j3.workspace.J3Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel

enum class DiagramLayout(val label: String) { TEXT("Text"), BOTH("Both"), DIAGRAM("Diagram") }

fun diagramLayout(saved: String?): DiagramLayout = DiagramLayout.entries.firstOrNull { it.name == saved } ?: DiagramLayout.BOTH

internal fun diagramTabTakes(name: String, local: Boolean, directory: Boolean, workspace: () -> Boolean): Boolean =
  local && !directory && diagramFileKind(name) != null && workspace()

internal class DiagramTextEditorProvider : FileEditorProvider, DumbAware {
  private val text get() = TextEditorProvider.getInstance()

  override fun accept(project: Project, file: VirtualFile): Boolean =
    diagramTabTakes(file.name, file.isInLocalFileSystem, file.isDirectory) { J3Workspace.isWorkspace(project) } &&
    text.accept(project, file)

  override fun acceptRequiresReadAction(): Boolean = false

  override fun createEditor(project: Project, file: VirtualFile): FileEditor {
    val kind = requireNotNull(diagramFileKind(file.name))
    val source = text.createEditor(project, file) as TextEditor
    return DiagramTextEditor(project, source, DiagramFilePanel(file, source.editor.document, kind), kind)
  }

  override fun getEditorTypeId(): String = "J3DiagramTextEditor"
  override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR
}

private const val LAYOUT_KEY = "j3.diagram.layout"

private fun DiagramLayout.platform() = when (this) {
  DiagramLayout.TEXT -> TextEditorWithPreview.Layout.SHOW_EDITOR
  DiagramLayout.BOTH -> TextEditorWithPreview.Layout.SHOW_EDITOR_AND_PREVIEW
  DiagramLayout.DIAGRAM -> TextEditorWithPreview.Layout.SHOW_PREVIEW
}

/** Pass the window's choice explicitly so the platform's application-wide layout never wins. */
internal class DiagramTextEditor(
  private val project: Project,
  source: TextEditor,
  val panel: DiagramFilePanel,
  kind: DiagramFileKind,
) : TextEditorWithPreview(
  source, panel, "j3 ${kind.title}", remembered(project).platform(), false,
  openingLayout(remembered(project), source.editor.document.textLength).platform(),
) {
  private var restoring = false
  // The preview is hidden in Text mode. Keep the size warning outside both halves of the splitter.
  private val container by lazy {
    JPanel(BorderLayout()).apply {
      // A tab that is not shown still counts toward the least width of its editor window (#78). The preview inside
      // keeps its own least size, which the divider between text and preview stops at.
      minimumSize = java.awt.Dimension(0, 0)
      add(super@DiagramTextEditor.getComponent(), BorderLayout.CENTER)
      add(panel.sizeWarning, BorderLayout.SOUTH)
    }
  }

  override fun getComponent(): JComponent = container

  private inner class Toggle(private val choice: DiagramLayout) : ToggleAction(choice.label, choice.label, null), DumbAware {
    init {
      templatePresentation.putClientProperty(ActionUtil.SHOW_TEXT_IN_TOOLBAR, true)
    }

    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun isSelected(e: AnActionEvent): Boolean = getLayout() == choice.platform()
    override fun setSelected(e: AnActionEvent, state: Boolean) {
      if (state) setLayout(choice.platform())
    }
  }

  override val showEditorAction: ToggleAction get() = Toggle(DiagramLayout.TEXT)
  override val showEditorAndPreviewAction: ToggleAction get() = Toggle(DiagramLayout.BOTH)
  override val showPreviewAction: ToggleAction get() = Toggle(DiagramLayout.DIAGRAM)
  override val isShowActionsInTabs: Boolean get() = true
  override val isShowFloatingToolbar: Boolean get() = false
  override fun createTabActions(): Array<AnAction> =
    arrayOf<AnAction>(showEditorAction, showEditorAndPreviewAction, showPreviewAction, Separator.create()) +
    fileTabActions()?.let { arrayOf<AnAction>(it) }.orEmpty()

  override fun onLayoutChange(oldValue: Layout?, newValue: Layout?) {
    if (restoring || newValue == null) return
    val choice = DiagramLayout.entries.first { it.platform() == newValue }
    PropertiesComponent.getInstance(project).setValue(LAYOUT_KEY, choice.name)
  }

  override fun setState(state: FileEditorState) {
    super.setState(state)
    showAs(openingLayout(remembered(project), editor.document.textLength))
  }

  /** A one-off request such as Open Source does not change the choice for the next file. */
  fun showAs(layout: DiagramLayout) {
    if (getLayout() == layout.platform()) return
    restoring = true
    try {
      setLayout(layout.platform())
    }
    finally {
      restoring = false
    }
  }

  fun revealSource() {
    if (getLayout() == Layout.SHOW_PREVIEW) showAs(DiagramLayout.BOTH)
  }

  companion object {
    fun remembered(project: Project) = diagramLayout(PropertiesComponent.getInstance(project).getValue(LAYOUT_KEY))
  }
}

/** Each split owns its pane and zoom. Only reading and layout use the shared diagram store. */
internal class DiagramFilePanel(private val file: VirtualFile, document: Document, kind: DiagramFileKind) : FileEditorBase() {
  val picture = PictureTabPanel(null, "", "")
  private val scope = CoroutineScope(Dispatchers.EDT)
  private val font = UIUtil.getLabelFont()
  val sizeWarning = JLabel(FILE_TOO_LARGE).apply {
    isVisible = fileTooLarge(document.textLength)
    border = picture.statusLine.border
    foreground = JBColor(KitColor.InkMuted.light, KitColor.InkMuted.dark)
  }

  init {
    picture.pane.checkeredWhenEmpty = false
    picture.statusLine.apply {
      putClientProperty("html.disable", true)
      font = this@DiagramFilePanel.font.deriveFont(kitType(this@DiagramFilePanel.font.size).secondary.size.toFloat())
      // An empty JLabel collapses. Reserve one line so a mistake never moves the drawing or changes Fit.
      preferredSize = java.awt.Dimension(0, getFontMetrics(font).height + insets.top + insets.bottom)
      // A long mistake must not hold the divider between text and preview (#78): the line is cut, not widened.
      minimumSize = java.awt.Dimension(0, preferredSize.height)
    }
    sizeWarning.font = picture.statusLine.font
    val texts = MutableStateFlow(document.immutableCharSequence)
    document.addDocumentListener(object : DocumentListener {
      override fun documentChanged(event: DocumentEvent) {
        texts.value = event.document.immutableCharSequence
      }
    }, this)
    scope.launch {
      val language = when (kind) {
        DiagramFileKind.MERMAID -> DiagramLanguage.MERMAID
      }
      fileShown(texts, Dispatchers.Default) { code ->
        // The tab can outlive a theme change. Only the theme lookup belongs on the UI thread.
        val dark = withContext(Dispatchers.EDT) { !JBColor.isBright() }
        Diagrams.result(DiagramKey(language, code, font.family, dark))
      }.collect { shown ->
        val current = picture.pane.content as? DiagramContent
        if (current?.drawing !== shown.drawing) {
          picture.pane.content = shown.drawing?.let { DiagramContent(it, font.family, font.size2D.toDouble() / BODY_SIZE) }
        }
        sizeWarning.isVisible = shown.line == FILE_TOO_LARGE
        status(if (sizeWarning.isVisible) "" else shown.line.orEmpty(), shown.red)
      }
    }
  }

  private fun status(line: String, red: Boolean = false) {
    val ink = if (red) KitColor.Danger else KitColor.InkMuted
    picture.statusLine.foreground = JBColor(ink.light, ink.dark)
    picture.statusLine.text = line
  }

  override fun getComponent(): JComponent = picture
  override fun getPreferredFocusedComponent(): JComponent = picture.pane
  override fun getName(): String = "Diagram"
  override fun getFile(): VirtualFile = file
  override fun isValid(): Boolean = file.isValid
  override fun dispose() {
    scope.cancel()
    super.dispose()
  }
}
