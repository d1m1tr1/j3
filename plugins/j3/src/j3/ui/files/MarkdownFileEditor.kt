package j3.ui.files

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.intellij.openapi.application.EDT
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intellij.icons.AllIcons
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ToggleAction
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
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import j3.ui.chat.HeadingLook
import j3.ui.chat.MarkdownMessage
import j3.ui.chat.PageMarkdown
import j3.ui.chat.ProvideChatMarkdown
import j3.workspace.J3Workspace
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.beans.PropertyChangeListener
import javax.swing.Icon
import javax.swing.JComponent

/** Whether the file called [name] is Markdown, by its ending. */
fun isMarkdown(name: String): Boolean {
  val dot = name.lastIndexOf('.')
  return dot > 0 && name.substring(dot + 1).lowercase() in setOf("md", "markdown")
}

/** How a Markdown tab is laid out. [label] is what its toggle is called. */
enum class PreviewLayout(val label: String) { SOURCE("Source"), BOTH("Source and preview"), PREVIEW("Preview") }

/** The layout a tab opens in: what was chosen last in this window ([saved]), and Source and preview before any choice. */
fun previewLayout(saved: String?): PreviewLayout = PreviewLayout.entries.firstOrNull { it.name == saved } ?: PreviewLayout.BOTH

/** A heading of [level] in the preview of a file, as the boards draw a page: 20 for the first, 15 for the second, never smaller than the text. */
fun pageHeading(level: Int): HeadingLook = when (level) {
  1 -> HeadingLook(20f, bold = true, rule = false, above = 0, below = 0)
  2 -> HeadingLook(15f, bold = true, rule = false, above = 4, below = 0)
  3 -> HeadingLook(14f, bold = true, rule = false, above = 4, below = 0)
  else -> HeadingLook(13f, bold = true, rule = false, above = 2, below = 0)
}

/** A preview draws this much of a file at most: the whole of a long one would hold the window up with every key. */
const val PREVIEW_MAX_CHARS = 200_000

/** What of [text] the preview draws: all of it up to [max] characters, else its start up to the end of a line, and whether it was cut. */
fun previewText(text: String, max: Int = PREVIEW_MAX_CHARS): Pair<String, Boolean> {
  if (text.length <= max) return text to false
  val line = text.lastIndexOf('\n', max - 1)
  return (if (line > 0) text.substring(0, line + 1) else text.substring(0, max)) to true
}

private const val LAYOUT_KEY = "j3.markdown.layout"

private fun platformLayout(layout: PreviewLayout) = when (layout) {
  PreviewLayout.SOURCE -> TextEditorWithPreview.Layout.SHOW_EDITOR
  PreviewLayout.BOTH -> TextEditorWithPreview.Layout.SHOW_EDITOR_AND_PREVIEW
  PreviewLayout.PREVIEW -> TextEditorWithPreview.Layout.SHOW_PREVIEW
}

private fun ownLayout(layout: TextEditorWithPreview.Layout?) = when (layout) {
  TextEditorWithPreview.Layout.SHOW_EDITOR -> PreviewLayout.SOURCE
  TextEditorWithPreview.Layout.SHOW_PREVIEW -> PreviewLayout.PREVIEW
  else -> PreviewLayout.BOTH
}

/**
 * The text of a draft of a plan that is in no file, for a tab: a draft the user has not approved is written nowhere.
 * It has no place on disk, and it is never written to.
 */
internal class PlanDraftFile(name: String, val draft: String) : com.intellij.testFramework.LightVirtualFile(name, draft) {
  init {
    isWritable = false
  }
}

/** A Markdown file in the j3 window: the platform's text editor beside a preview that j3 draws as it draws a message. */
internal class MarkdownFileEditorProvider : FileEditorProvider, DumbAware {
  override fun accept(project: Project, file: VirtualFile): Boolean =
    (file.isInLocalFileSystem || file is PlanDraftFile) && !file.isDirectory && isMarkdown(file.name) && J3Workspace.isWorkspace(project)

  override fun acceptRequiresReadAction(): Boolean = false

  override fun createEditor(project: Project, file: VirtualFile): FileEditor {
    val source = TextEditorProvider.getInstance().createEditor(project, file) as TextEditor
    return MarkdownFileEditor(project, source, MarkdownPreview(file, source.editor.document, project)).also { it.colours = MarkdownSourceColours(source.editor, it) }
  }

  override fun getEditorTypeId(): String = "J3MarkdownEditor"
  override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR
}

/**
 * Source, preview, or both side by side. The three toggles are at the right of the tab row. The choice is the
 * window's: it is remembered with the j3 window, not with the file, and the next tab opens in it.
 */
internal class MarkdownFileEditor(private val project: Project, source: TextEditor, private val preview: MarkdownPreview) :
  TextEditorWithPreview(source, preview, "j3 Markdown", platformLayout(remembered(project)), false, platformLayout(remembered(project))) {

  private inner class Toggle(private val layout: PreviewLayout, icon: Icon) : ToggleAction(layout.label, layout.label, icon), DumbAware {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun isSelected(e: AnActionEvent): Boolean = ownLayout(getLayout()) == layout
    override fun setSelected(e: AnActionEvent, state: Boolean) {
      if (state) setLayout(platformLayout(layout))
    }
  }

  override val showEditorAction: ToggleAction get() = Toggle(PreviewLayout.SOURCE, AllIcons.General.LayoutEditorOnly)
  override val showEditorAndPreviewAction: ToggleAction get() = Toggle(PreviewLayout.BOTH, AllIcons.General.LayoutEditorPreview)
  override val showPreviewAction: ToggleAction get() = Toggle(PreviewLayout.PREVIEW, AllIcons.General.LayoutPreviewOnly)
  // The three toggles, a line, then what every file tab has: Add file to message and Tab options.
  override fun createTabActions(): Array<com.intellij.openapi.actionSystem.AnAction> =
    arrayOf(showEditorAction, showEditorAndPreviewAction, showPreviewAction, com.intellij.openapi.actionSystem.Separator.create()) +
    fileTabActions()?.let { arrayOf<com.intellij.openapi.actionSystem.AnAction>(it) }.orEmpty()

  override val isShowActionsInTabs: Boolean get() = true
  override val isShowFloatingToolbar: Boolean get() = false

  /** True while the tab takes back what the platform kept for this file: that is not a choice of the user's. */
  private var restoring = false

  override fun onLayoutChange(oldValue: Layout?, newValue: Layout?) {
    if (!restoring && newValue != null) PropertiesComponent.getInstance(project).setValue(LAYOUT_KEY, ownLayout(newValue).name)
  }

  override fun setState(state: FileEditorState) {
    restoring = true
    try {
      super.setState(state)
      // The platform keeps a layout for each file. The window's choice holds for every file.
      val wanted = platformLayout(remembered(project))
      if (getLayout() != wanted) setLayout(wanted)
    }
    finally {
      restoring = false
    }
  }

  /** Shows this tab as [layout] for now. The choice that is remembered for the window stays what it was. */
  fun showAs(layout: PreviewLayout) {
    restoring = true
    try {
      setLayout(platformLayout(layout))
    }
    finally {
      restoring = false
    }
  }

  /** What colours the source; it ends with the tab. */
  var colours: MarkdownSourceColours? = null

  /** A line for whoever checks the tab without looking at it. */
  fun describe(): String = "layout=${ownLayout(getLayout()).label} previewChars=${preview.shown().length} sourceColours=${colours?.count()}"

  companion object {
    fun remembered(project: Project): PreviewLayout = previewLayout(PropertiesComponent.getInstance(project).getValue(LAYOUT_KEY))
  }
}

/**
 * The preview of a Markdown file: its text as it is in the editor now, drawn by the renderer of messages. So it
 * loads no picture, reads no HTML, and follows only web links, in the browser. It follows what is typed.
 */
internal class MarkdownPreview(private val file: VirtualFile, document: Document, private val project: Project? = null) : UserDataHolderBase(), FileEditor {
  private val text = MutableStateFlow<CharSequence>(document.immutableCharSequence)

  init {
    document.addDocumentListener(object : DocumentListener {
      override fun documentChanged(event: DocumentEvent) {
        // The text as it is now, without a copy: it is made a string off the UI thread.
        text.value = event.document.immutableCharSequence
      }
    }, this)
  }

  fun shown(): String = text.value.toString()

  @OptIn(FlowPreview::class)
  private val panel: JComponent by lazy {
    val first = previewText(text.value.toString())
    // What is typed is drawn a moment after the last key, not with each one; the text is made ready off the UI thread.
    val settled = text.debounce(150).map { previewText(it.toString()) }.flowOn(kotlinx.coroutines.Dispatchers.Default)
    j3.ui.j3ComposePanel {
      val shown by settled.collectAsState(first)
      // A link to a file of the project the page is in opens it at its line; the projects are read off the UI thread.
      val scope = androidx.compose.runtime.rememberCoroutineScope()
      val place by androidx.compose.runtime.produceState<j3.ui.chat.MarkdownPlace?>(null, file) {
        val owner = project ?: return@produceState
        val path = file.takeIf { it.isInLocalFileSystem }?.toNioPath() ?: return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
          val folder = file.getUserData(OWNER)?.folder?.let { java.nio.file.Path.of(it) }?.takeIf { path.startsWith(it) }
            ?: j3.ui.chat.markdownFolder(path, j3.projects.J3Projects().list())
          j3.ui.chat.MarkdownPlace(folder, path.parent ?: folder, project = folder.toString()) { target ->
            scope.launch(kotlinx.coroutines.Dispatchers.EDT) {
              val from = file.getUserData(OWNER)?.takeIf { it.folder == folder.toString() && j3.threads.isHtmlPath(target.path) }
              j3.ui.right.openInEditor(owner, folder.toString(), target.path, line = target.line, owner = from, html = true)
            }
          }
        }
      }
      PreviewPage(shown.first, cut = shown.second, place = place)
    }
  }

  override fun getComponent(): JComponent = panel
  override fun getPreferredFocusedComponent(): JComponent = panel
  override fun getName(): String = "Preview"
  override fun setState(state: FileEditorState) {}
  override fun isModified(): Boolean = false
  override fun isValid(): Boolean = file.isValid
  override fun addPropertyChangeListener(listener: PropertyChangeListener) {}
  override fun removePropertyChangeListener(listener: PropertyChangeListener) {}
  override fun getFile(): VirtualFile = file
  override fun dispose() {}
}

/** The page of a preview: the text of the file as Markdown, 16 above and below and 24 beside it, scrolling. */
@Composable
internal fun PreviewPage(markdown: String, cut: Boolean = false, place: j3.ui.chat.MarkdownPlace? = null) {
  ProvideChatMarkdown {
  androidx.compose.runtime.CompositionLocalProvider(j3.ui.chat.LocalMarkdownPlace provides place) {
    PageMarkdown(::pageHeading) {
      Box(Modifier.fillMaxSize().background(j3.ui.shadeColor(j3.ui.J3Palette.panel))) {
        SelectionContainer {
          Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp)) {
            MarkdownMessage(markdown)
            if (cut) org.jetbrains.jewel.ui.component.Text(
              "The preview ends here: it shows the first $PREVIEW_MAX_CHARS characters of the file. The source has all of it.",
              color = org.jetbrains.jewel.foundation.theme.JewelTheme.globalColors.text.info, modifier = Modifier.padding(top = 12.dp),
            )
          }
        }
      }
    }
  }
  }
}
