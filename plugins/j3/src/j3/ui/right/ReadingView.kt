package j3.ui.right

import j3.ui.kit.KitColor
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSizes
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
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
 * ring of the kit with its words and still row shapes; `No changes in <project>.`; or the reason in amber with `Try again`.
 * [indent] is the left of the words, as the rows of the list have it. Made and used on the UI thread.
 */
internal class ReadingView(
  private val indent: Int, private val motion: () -> j3.ui.kit.SwingMotion? = j3.ui.MotionService::swingOrNull, retry: () -> Unit,
) : JPanel() {
  private val top = JBLabel().apply { iconTextGap = KitSwing.space(KitSpace.s1_5) }
  private val words = JBLabel().apply { foreground = KitSwing.color(KitColor.InkMuted); font = KitSwingType().secondary; iconTextGap = KitSwing.space(KitSpace.s2) }
  private val again = ActionLink(TRY_AGAIN) { retry() }
  private val shapes = List(READING_SHAPES) { RowShape(listOf(140, 110, 170)[it % 3]) }

  /** What it shows now, for a dev run. */
  var said: String = ""
    private set

  init {
    layout = BoxLayout(this, BoxLayout.Y_AXIS)
    isOpaque = false
    alignmentX = LEFT_ALIGNMENT
    add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { isOpaque = false; alignmentX = LEFT_ALIGNMENT; border = JBUI.Borders.empty(KitSpace.s1, rendererLeft(1), 0, KitSpace.s3); add(top) })
    add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { isOpaque = false; alignmentX = LEFT_ALIGNMENT; border = JBUI.Borders.empty(KitSpace.s1_5, indent, KitSpace.s1, KitSpace.s3); add(words) })
    add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { isOpaque = false; alignmentX = LEFT_ALIGNMENT; border = JBUI.Borders.empty(KitSpace.s0_5, indent, KitSpace.s1, KitSpace.s3); add(again) })
    for (shape in shapes) add(shape)
    add(javax.swing.Box.createVerticalGlue())
  }

  /**
   * Shows [shown] under the folder's row [root] (its name and where it is; null for none, as Changes has).
   * [ListShown.Rows] and [ListShown.Waiting] show nothing here. [since] is when the read began, in ms of the system's
   * clock: its ring waits what is left of its start delay, and another read gets a ring of its own.
   */
  fun show(shown: ListShown, root: RootRow? = null, since: Long? = null) {
    top.parent.isVisible = root != null
    if (root != null) {
      top.icon = j3.ui.files.FilePictures.folder
      top.text = "<html>${com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(root.name)}&nbsp;&nbsp;<font color='#${Integer.toHexString(KitSwing.color(KitColor.InkMuted).rgb and 0xFFFFFF).padStart(6, '0')}'>" +
                 "${com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(root.path)}</font></html>"
    }
    val reading = shown as? ListShown.Reading
    words.icon = j3.ui.kit.liveRing(words, reading != null, motion(), work = since, ranMs = since?.let { System.currentTimeMillis() - it } ?: 0)
    words.accessibleContext.accessibleDescription = j3.ui.kit.LOADING_SAID.takeIf { reading != null }
    words.text = when (shown) {
      is ListShown.Reading -> shown.words
      is ListShown.Empty -> shown.words
      is ListShown.Failed -> shown.reason
      else -> ""
    }
    words.foreground = if (shown is ListShown.Failed) KitSwing.color(KitColor.Warning) else KitSwing.color(KitColor.InkMuted)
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

    override fun getPreferredSize(): Dimension = Dimension(KitSwing.space(indent + KitSizes.ICON + KitSpace.s2 + width + KitSpace.s3), KitSwing.space(KitSizes.ROW1))

    override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, preferredSize.height)

    override fun paintComponent(g: Graphics) {
      val g2 = g.create() as Graphics2D
      try {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = KitSwing.color(KitColor.SurfaceControl)
        val top = (height - KitSwing.space(KitSpace.s3)) / 2
        val arc = KitSwing.space(KitSpace.s1_5)
        g2.fillRoundRect(JBUI.scale(indent), top, KitSwing.space(KitSizes.ICON), KitSwing.space(KitSpace.s3), arc, arc)
        g2.fillRoundRect(KitSwing.space(indent + KitSizes.ICON + KitSpace.s2), top, JBUI.scale(width), KitSwing.space(KitSpace.s3), arc, arc)
      }
      finally {
        g2.dispose()
      }
    }
  }
}
