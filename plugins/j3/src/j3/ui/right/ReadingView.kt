package j3.ui.right

import com.intellij.ui.AnimatedIcon
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import j3.ui.J3Colors
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * The state of a list before its first read ends, and after it ends with nothing (board `FilesStates`): the turning
 * mark with its words and still row shapes; `No changes in <project>.`; or the reason in amber with `Try again`.
 * [indent] is the left of the words, as the rows of the list have it. Made and used on the UI thread.
 */
internal class ReadingView(private val indent: Int, retry: () -> Unit) : JPanel() {
  private val top = JBLabel().apply { iconTextGap = JBUI.scale(6) }
  private val words = JBLabel().apply { foreground = J3Colors.dim; font = JBUI.Fonts.smallFont(); iconTextGap = JBUI.scale(8) }
  private val again = ActionLink(TRY_AGAIN) { retry() }
  private val shapes = List(READING_SHAPES) { RowShape(listOf(140, 110, 170)[it % 3]) }

  /** What it shows now, for a dev run. */
  var said: String = ""
    private set

  init {
    layout = BoxLayout(this, BoxLayout.Y_AXIS)
    isOpaque = false
    alignmentX = LEFT_ALIGNMENT
    add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { isOpaque = false; alignmentX = LEFT_ALIGNMENT; border = JBUI.Borders.empty(3, rendererLeft(1), 0, 10); add(top) })
    add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { isOpaque = false; alignmentX = LEFT_ALIGNMENT; border = JBUI.Borders.empty(6, indent, 4, 10); add(words) })
    add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { isOpaque = false; alignmentX = LEFT_ALIGNMENT; border = JBUI.Borders.empty(0, indent, 4, 10); add(again) })
    for (shape in shapes) add(shape)
    add(javax.swing.Box.createVerticalGlue())
  }

  /**
   * Shows [shown] under the folder's row [root] (its name and where it is; null for none, as Changes has).
   * [ListShown.Rows] and [ListShown.Waiting] show nothing here.
   */
  fun show(shown: ListShown, root: RootRow? = null) {
    top.parent.isVisible = root != null
    if (root != null) {
      top.icon = j3.ui.files.FilePictures.folder
      top.text = "<html>${com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(root.name)}&nbsp;&nbsp;<font color='#${Integer.toHexString(J3Colors.dim.rgb and 0xFFFFFF).padStart(6, '0')}'>" +
                 "${com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(root.path)}</font></html>"
    }
    val reading = shown as? ListShown.Reading
    words.icon = if (reading != null) AnimatedIcon.Default.INSTANCE else null
    words.text = when (shown) {
      is ListShown.Reading -> shown.words
      is ListShown.Empty -> shown.words
      is ListShown.Failed -> shown.reason
      else -> ""
    }
    words.foreground = if (shown is ListShown.Failed) J3Colors.amber else J3Colors.dim
    again.parent.isVisible = shown is ListShown.Failed
    for (shape in shapes) shape.isVisible = reading != null
    said = when (shown) {
      is ListShown.Reading -> "reading '${shown.words}' shapes=${shown.shapes}"
      is ListShown.Empty -> "empty '${shown.words}'"
      is ListShown.Failed -> "failed '${shown.reason}' $TRY_AGAIN"
      ListShown.Rows -> "rows"
      ListShown.Waiting -> "waiting"
    }
    revalidate()
    repaint()
  }

  /** A still row shape: a short mark and a bar [width] px long, in the colour of a row under the pointer. No shimmer. */
  private inner class RowShape(private val width: Int) : JComponent() {
    init {
      alignmentX = LEFT_ALIGNMENT
    }

    override fun getPreferredSize(): Dimension = Dimension(JBUI.scale(indent + 14 + 8 + width + 10), JBUI.scale(18))

    override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, preferredSize.height)

    override fun paintComponent(g: Graphics) {
      val g2 = g.create() as Graphics2D
      try {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = J3Colors.hover
        val top = (height - JBUI.scale(10)) / 2
        val arc = JBUI.scale(6)
        g2.fillRoundRect(JBUI.scale(indent), top, JBUI.scale(14), JBUI.scale(10), arc, arc)
        g2.fillRoundRect(JBUI.scale(indent + 14 + 8), top, JBUI.scale(width), JBUI.scale(10), arc, arc)
      }
      finally {
        g2.dispose()
      }
    }
  }
}
