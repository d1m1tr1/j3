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
import com.intellij.openapi.fileEditor.impl.EditorTabTitleProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.awt.RelativePoint
import j3.code.ui.NavShades
import j3.code.ui.VENDORED_MARK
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
        range = nav.engine.nameAt(file.path, text, offset)
        if (range != null) parts = nav.engine.hover(file.path, text, offset)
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
  }
}

/** The title of the tab of a file in a vendored or installed package inside a root: its name, and `vendored` after it. Null for any other file. */
fun vendoredTitle(name: String, relative: String?): String? = if (relative != null && vendoredPath(relative)) "$name  $VENDORED_MARK" else null

/** Marks the tab of a file of a vendored folder (board `Definition`, 4). Reads what is kept in memory. */
internal class VendoredTabTitleProvider : EditorTabTitleProvider, DumbAware {
  override fun getEditorTabTitle(project: Project, file: VirtualFile): String? {
    if (!file.isInLocalFileSystem || file.isDirectory || !J3Workspace.isWorkspace(project)) return null
    return vendoredTitle(file.name, project.getServiceIfCreated(CodeNav::class.java)?.engine?.place(file.path)?.second)
  }
}
