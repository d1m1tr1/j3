package j3.nav

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseEventArea
import com.intellij.openapi.editor.event.EditorMouseListener
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.EffectType
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.awt.RelativePoint
import j3.code.ui.NavShades
import j3.code.ui.hoverContent
import j3.code.ui.notIndexedStrip
import j3.code.vendoredPath
import j3.workspace.J3Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Cursor
import java.awt.Point
import java.awt.event.MouseEvent

private val NAV: Key<NavEditor> = Key.create("j3.nav.editor")

/** Whether the key that follows a name is held with this event of the mouse: ⌘ on a Mac, Ctrl elsewhere, and no other. */
internal fun followKey(e: MouseEvent): Boolean = (if (SystemInfo.isMac) e.isMetaDown && !e.isControlDown else e.isControlDown && !e.isMetaDown) && !e.isAltDown && !e.isShiftDown

/**
 * Gives every editor of a file j3 parses, in the j3 window, the click that follows a name: the tab of a file, and
 * the side of a diff that shows the file on disk (the other side shows a revision, which is no file). A file that
 * is not indexed says so in a strip at the top of its tab.
 */
internal class NavEditorListener : EditorFactoryListener {
  override fun editorCreated(event: EditorFactoryEvent) {
    val editor = event.editor as? EditorEx ?: return
    val project = editor.project ?: return
    // A file too large to be parsed has no names to follow; its tab still says that it is not indexed.
    val file = navWhere(project, editor, anySize = true) ?: return
    val nav = NavEditor(project, editor, file)
    editor.putUserData(NAV, nav)
    if (navWhere(project, editor) != null) {
      editor.addEditorMouseListener(nav)
      editor.addEditorMouseMotionListener(nav)
    }
    nav.start()
  }

  override fun editorReleased(event: EditorFactoryEvent) {
    event.editor.getUserData(NAV)?.end()
  }
}

/** The editor's own part of navigation: the name under ⌘ underlined with its hover line, the click, and the strip of a file that is not indexed. On the UI thread, but for what it hands to the engine. */
internal class NavEditor(private val project: Project, private val editor: EditorEx, private val file: NavWhere) : EditorMouseListener, EditorMouseMotionListener {
  private val ui = Dispatchers.EDT + ModalityState.any().asContextElement()
  private var underline: RangeHighlighter? = null
  private var under: IntRange? = null
  private var hover: JBPopup? = null
  private val asks = HoverAsks()
  private var unsubscribe: (() -> Unit)? = null

  fun start() {
    val nav = CodeNav.of(project)
    // A tab of a parsed language: its root is read, off this thread, when it was not yet.
    nav.scope.launch(Dispatchers.Default) {
      nav.engine.tabShown(file.path)
      // A file of Java, Kotlin or Python: its root gets its module for the IDE's own plugins.
      PluginNav.of(project).tabShown(file.path)
      strip()
    }
    // What is known of the file changes when its root was read.
    val root = nav.engine.place(file.path)?.first?.root
    unsubscribe = nav.index.onChange { changed -> if (changed == root) nav.scope.launch(Dispatchers.Default) { strip() } }
  }

  fun end() {
    unsubscribe?.invoke()
    clear()
  }

  /** Off the UI thread: asks whether the file is indexed, and shows or takes away the strip on it. */
  private suspend fun strip() {
    val line = CodeNav.of(project).engine.notIndexed(file.path)
    withContext(ui) {
      if (editor.isDisposed) return@withContext
      if (line == null) { if (editor.getUserData(STRIP) != null) { editor.headerComponent = null; editor.putUserData(STRIP, null) } }
      else if (editor.getUserData(STRIP) != line) { editor.headerComponent = notIndexedStrip(line, appLook()); editor.putUserData(STRIP, line) }
    }
    if (line != null) quietWraps()
  }

  /**
   * The strip of j3 stands at the top of this tab, and the platform's own strip about very long lines is not
   * shown above it: a file too large to be indexed is often one of such lines, and one strip says what matters.
   * The lines stay wrapped; only the platform's saying so is taken away, as its own `Hide` does, once it has come:
   * the platform decides to wrap when the tab is first laid out, which can be after this strip is there.
   */
  private suspend fun quietWraps() {
    repeat(WRAP_LOOKS) {
      val done = withContext(ui) {
        if (editor.isDisposed || editor.getUserData(STRIP) == null) return@withContext true
        if (editor.getUserData(com.intellij.openapi.editor.impl.EditorImpl.FORCED_SOFT_WRAPS) != true) return@withContext false
        editor.putUserData(com.intellij.openapi.editor.impl.EditorImpl.FORCED_SOFT_WRAPS, null)
        editor.virtualFile?.let { com.intellij.ui.EditorNotifications.getInstance(project).updateNotifications(it) }
        true
      }
      if (done) return
      kotlinx.coroutines.delay(WRAP_LOOK_MS)
    }
  }

  /** Takes away what is shown under the pointer. What is being asked goes on, and its answer is not shown ([HoverAsks.cleared]). */
  private fun clear() {
    asks.cleared()
    hide()
  }

  private fun hide() {
    underline?.let { (editor as Editor).markupModel.removeHighlighter(it) }
    underline = null
    under = null
    hover?.cancel()
    hover = null
    if (!editor.isDisposed) editor.setCustomCursor(NavEditor::class.java, null)
  }

  override fun mouseExited(event: EditorMouseEvent) = clear()

  override fun mouseMoved(event: EditorMouseEvent) {
    if (!followKey(event.mouseEvent) || event.area != EditorMouseEventArea.EDITING_AREA || !event.isOverText) {
      // Also what was asked and has not answered yet: the key is no longer held, or the pointer is over no text.
      if (under != null || asks.pending) clear()
      return
    }
    val offset = event.offset
    if (under?.let { offset in it.first..it.last + 1 } == true) return
    // One asking at a time. The pointer moved on while one runs: that place is asked about when the running one has answered.
    val now = asks.moved(offset) ?: return
    hide()
    ask(now)
  }

  /** On the UI thread: asks about the name at [offset], off it, and shows the answer when the pointer is still there; then asks about the place the pointer went to meanwhile. */
  private fun ask(offset: Int) {
    val snapshot = editor.document.immutableCharSequence
    val nav = CodeNav.of(project)
    nav.scope.launch(Dispatchers.Default) {
      var range: IntRange? = null
      var parts: List<j3.code.ui.Part>? = null
      try {
        val text = snapshot.toString()
        if (j3.code.pluginLanguage(file.path)) {
          val plugins = PluginNav.of(project)
          range = plugins.nameAt(file.path, offset)
          if (range != null) parts = plugins.hover(file.path, offset)
        }
        else {
          range = nav.engine.nameAt(file.path, text, offset)
          if (range != null) parts = nav.engine.hover(file.path, text, offset)
        }
      }
      finally {
        // Whatever became of the asking, the next one may be made.
        withContext(kotlinx.coroutines.NonCancellable + ui) {
          val (show, next) = asks.answered(offset)
          if (editor.isDisposed) return@withContext
          // The place the pointer moved to while this was asked: asked about now, with the text as it is now.
          if (next != null) {
            if (next <= editor.document.textLength) ask(next) else asks.answered(next)
            return@withContext
          }
          val found = range
          if (!show || found == null || found.last >= editor.document.textLength) return@withContext
          under = found
          val look = appLook()
          val attributes = TextAttributes(look.color(NavShades.link), null, look.color(NavShades.link), EffectType.LINE_UNDERSCORE, java.awt.Font.PLAIN)
          underline = (editor as Editor).markupModel.addRangeHighlighter(found.first, found.last + 1, HighlighterLayer.HYPERLINK, attributes, HighlighterTargetArea.EXACT_RANGE)
          editor.setCustomCursor(NavEditor::class.java, Cursor.getPredefinedCursor(Cursor.HAND_CURSOR))
          parts?.let { line ->
            // Under the line of the name, at its start.
            val at = editor.offsetToXY(found.first).let { Point(it.x, it.y + editor.lineHeight + 2) }
            hover = showNavPopup(editor, hoverContent(line, look), RelativePoint(editor.contentComponent, at), focus = false)
          }
        }
      }
    }
  }

  private companion object {
    val STRIP: Key<String> = Key.create("j3.nav.strip")

    /** How often, and how far apart, the tab is looked at for the platform's strip about long lines: for five seconds after j3's own is there. */
    const val WRAP_LOOKS = 20
    const val WRAP_LOOK_MS = 250L
  }
}

/** Whether the tab of the file at [relative] of its root carries the `vendored` mark: a file in a vendored or installed package inside a root. Not a file of no root. */
fun vendoredTab(relative: String?): Boolean = relative != null && vendoredPath(relative)

/** The `vendored` mark as the board `Definition` (4) draws it, as a picture for the row of a tab: the one mark of [j3.code.ui.vendoredMarkContent], drawn where the tab asks. */
private class VendoredChip : javax.swing.Icon {
  private fun mark() = j3.code.ui.vendoredMarkContent(appLook()).also { it.size = it.preferredSize }
  override fun getIconWidth(): Int = mark().preferredSize.width
  override fun getIconHeight(): Int = mark().preferredSize.height
  override fun paintIcon(c: java.awt.Component?, g: java.awt.Graphics, x: Int, y: Int) {
    val at = g.create(x, y, iconWidth, iconHeight)
    try { mark().paint(at) } finally { at.dispose() }
  }
}

/** The mark in the row of a tab, between the name and the cross: it is said, not pressed. */
private class VendoredChipAction : com.intellij.openapi.project.DumbAwareAction(null, "In a vendored or installed package: not searched, and not followed further", VendoredChip()) {
  override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.EDT
  override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) {}
}

/** On the UI thread: the rows' parts of every tab of the window and of the editor windows taken out of it. */
private fun tabLabels(project: Project): List<com.intellij.ui.tabs.impl.TabLabel> =
  com.intellij.openapi.fileEditor.ex.FileEditorManagerEx.getInstanceEx(project).windows.flatMap { com.intellij.util.ui.UIUtil.findComponentsOfType(it.component, com.intellij.ui.tabs.impl.TabLabel::class.java) }

/**
 * On the UI thread: the tabs of [file] carry the `vendored` mark, or carry it no longer ([marked]). The mark stands
 * first among what the row of a tab holds after its name, so the cross stays last. True when a tab of the file was found.
 */
internal fun markVendoredTabs(project: Project, file: VirtualFile, marked: Boolean): Boolean {
  var found = false
  for (label in tabLabels(project)) {
    val info = label.info
    if (info.`object` != file) continue
    found = true
    val group = info.tabLabelActions as? com.intellij.openapi.actionSystem.DefaultActionGroup ?: continue
    val has = group.childActionsOrStubs.firstOrNull { it is VendoredChipAction }
    if (marked && has == null) group.add(VendoredChipAction(), com.intellij.openapi.actionSystem.Constraints.FIRST)
    else if (!marked && has != null) group.remove(has)
    else continue
    label.setTabActions(group)
    label.revalidate()
    label.repaint()
  }
  return found
}

/** For a dev command: whether a tab of [file] carries the mark. On the UI thread. */
internal fun vendoredTabMarked(project: Project, file: VirtualFile): Boolean {
  return tabLabels(project).any { label ->
    label.info.`object` == file && (label.info.tabLabelActions as? com.intellij.openapi.actionSystem.DefaultActionGroup)?.childActionsOrStubs?.any { it is VendoredChipAction } == true
  }
}

/** Marks the tab of a file of a vendored folder when it opens and when it comes to the front (board `Definition`, 4): the mark is a chip in the tab, and the tab is called by the file's name alone. Reads what is kept in memory. */
internal class VendoredTabs(private val project: Project) : com.intellij.openapi.fileEditor.FileEditorManagerListener {
  private fun mark(file: VirtualFile?) {
    if (file == null || !file.isInLocalFileSystem || file.isDirectory || !J3Workspace.isWorkspace(project)) return
    // After the tab is in its row.
    com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater({
      if (project.isDisposed || !file.isValid) return@invokeLater
      markVendoredTabs(project, file, vendoredTab(project.getServiceIfCreated(CodeNav::class.java)?.engine?.place(file.path)?.second))
    }, ModalityState.any())
  }

  override fun fileOpened(source: com.intellij.openapi.fileEditor.FileEditorManager, file: VirtualFile) = mark(file)
  override fun selectionChanged(event: com.intellij.openapi.fileEditor.FileEditorManagerEvent) = mark(event.newFile)
}
