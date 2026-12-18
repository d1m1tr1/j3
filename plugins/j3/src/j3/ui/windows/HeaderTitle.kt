package j3.ui.windows

import j3.ui.kit.KitColor
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import j3.ui.kit.KitSpace
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import java.awt.Dimension

/**
 * [title] as it is drawn in [room], measured by [measure]: whole when it fits, else as many of its first words as
 * fit with `…` after them, and nothing when not even its first word does. A word is never cut: half a word reads
 * as another word. The whole title is in the tooltip of whoever draws this.
 */
fun wordsThatFit(title: String, room: Int, measure: (String) -> Int): String {
  val words = title.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
  if (words.isEmpty() || room <= 0) return ""
  val whole = words.joinToString(" ")
  if (measure(whole) <= room) return whole
  for (kept in words.size - 1 downTo 1) {
    val cut = words.take(kept).joinToString(" ") + "…"
    if (measure(cut) <= room) return cut
  }
  return ""
}

/**
 * The dim words beside the title of a window. They want the room of all their words, and in less room they show
 * whole words only ([wordsThatFit]); the tooltip always has all of them.
 */
internal class DimTitle : JBLabel() {
  private var whole = ""

  init {
    font = KitSwingType().secondary
    foreground = KitSwing.color(KitColor.InkMuted)
    border = JBUI.Borders.emptyLeft(KitSpace.s1)
  }

  /** Says [title], cut to the length of a header ([headerWords]). */
  fun say(title: String) {
    val line = headerWords(title)
    toolTipText = title.ifBlank { null }
    if (line == whole) return
    whole = line
    fit()
    revalidate()
    repaint()
  }

  private fun fit() {
    val box = insets
    // The part of the label that is in sight: a header gives a label its whole width and cuts what does not fit.
    val seen = if (isShowing) minOf(width, visibleRect.width) else width
    val shown = wordsThatFit(whole, seen - box.left - box.right, getFontMetrics(font)::stringWidth)
    if (text != shown) super.setText(shown)
  }

  override fun paintComponent(g: java.awt.Graphics) {
    // Asked again where it is drawn: the header changes what is in sight without changing the label's size.
    fit()
    super.paintComponent(g)
  }

  /** The room of all the words, whatever is drawn now: with more room the words come back. */
  override fun getPreferredSize(): Dimension {
    val box = insets
    val metrics = getFontMetrics(font)
    return Dimension(metrics.stringWidth(whole) + box.left + box.right, metrics.height + box.top + box.bottom)
  }

  override fun getMinimumSize(): Dimension = Dimension(0, preferredSize.height)

  override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
    super.setBounds(x, y, width, height)
    fit()
  }
}
