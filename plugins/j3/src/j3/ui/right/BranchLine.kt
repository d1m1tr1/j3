package j3.ui.right

import com.intellij.ui.components.JBLabel
import j3.ui.Ink
import j3.ui.J3Colors
import j3.ui.J3Palette
import j3.ui.diff.clipped
import j3.ui.windows.J3Icons
import java.awt.Dimension
import java.awt.Graphics

/** The parts of [text] that a reader sees as one character each: an emoji, or a letter with its accents, is one part. */
private fun graphemes(text: String): List<String> {
  val breaks = java.text.BreakIterator.getCharacterInstance()
  breaks.setText(text)
  val parts = mutableListOf<String>()
  var start = breaks.first()
  var end = breaks.next()
  while (end != java.text.BreakIterator.DONE) {
    parts += text.substring(start, end)
    start = end
    end = breaks.next()
  }
  return parts
}

/**
 * The branch line as it is drawn in [room], measured by [measure]. It is whole when it fits. Else the name of the
 * branch is cut in the middle with `…`, as little as can be, so that the [counts] stay. The cut keeps whole
 * characters: it never splits an emoji or a letter from its accent. With no room for any of the name, the [counts]
 * are cut at their end.
 */
fun branchLineFit(branch: String, counts: String, room: Int, measure: (String) -> Int): String {
  val whole = "$branch · $counts"
  if (measure(whole) <= room) return whole
  val parts = graphemes(branch)
  for (kept in parts.size - 1 downTo 1) {
    val cut = parts.take((kept + 1) / 2).joinToString("") + "…" + parts.takeLast(kept / 2).joinToString("") + " · " + counts
    if (measure(cut) <= room) return cut
  }
  return clipped(counts, room, measure)
}

/**
 * The dim words of the branch line in the theme that is [dark] or light. They are on the ground of the bottom of
 * the Changes window, and on the window ground.
 */
fun branchLineInks(dark: Boolean): List<Ink> = listOf(
  j3.ui.ink("Branch line", J3Palette.boxDim, J3Palette.panel, dark),
  j3.ui.ink("Branch line on the window ground", J3Palette.boxDim, J3Palette.window, dark),
)

/**
 * The line `[branch glyph] paste-fix · 0 ahead, 0 behind main` at the bottom of the Changes window. The glyph is
 * decoration, and a thread with no branch has no glyph. A name that is too long for the room is cut so that the
 * counts stay. The tooltip and the accessible name always say the whole line.
 */
internal class BranchLine : JBLabel() {
  /** The whole line, as the tooltip says it; empty while there is nothing to say. */
  var whole: String = ""
    private set
  private var branch: String? = null
  private var counts = ""

  init {
    foreground = J3Colors.boxDim
    iconTextGap = 6
  }

  /** Says the line for [branch] (none for a thread with no branch) and the [counts] of its state; no [counts] say nothing. */
  fun say(branch: String?, counts: String) {
    val name = branch?.takeIf { it.isNotBlank() }
    val line = if (counts.isEmpty()) "" else if (name == null) counts else "$name · $counts"
    if (line == whole && name == this.branch) return
    icon = if (name == null) null else J3Icons.Branch
    whole = line
    this.branch = name
    this.counts = counts
    toolTipText = line.ifEmpty { null }
    getAccessibleContext().accessibleName = line.ifEmpty { null }
    fit()
    revalidate()
    repaint()
  }

  private fun fit() {
    val box = insets
    val seen = if (isShowing) minOf(width, visibleRect.width) else width
    val room = seen - box.left - box.right - (icon?.let { it.iconWidth + iconTextGap } ?: 0)
    val measure = getFontMetrics(font)::stringWidth
    val name = branch
    val shown = if (whole.isEmpty()) "" else if (name == null) clipped(counts, room, measure) else branchLineFit(name, counts, room, measure)
    if (text != shown) super.setText(shown)
  }

  override fun paintComponent(g: Graphics) {
    fit()
    super.paintComponent(g)
  }

  /** The window gives the line its width: a long name never widens the window. */
  override fun getPreferredSize(): Dimension = Dimension(insets.left + insets.right + (icon?.iconWidth ?: 0), super.getPreferredSize().height)

  override fun getMinimumSize(): Dimension = Dimension(0, preferredSize.height)

  override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
    super.setBounds(x, y, width, height)
    fit()
  }
}
