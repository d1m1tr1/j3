package j3.ui

import com.intellij.ui.JBColor

/** One colour of j3 in both themes, as `0xRRGGBB`. */
data class Shade(val light: Int, val dark: Int) {
  /** The shade of the theme, opaque, as `0xAARRGGBB`. */
  fun argb(dark: Boolean): Long = 0xFF000000L or (if (dark) this.dark else light).toLong()
}

/**
 * The colours j3 names itself, with the values of the boards for the dark theme. A colour that the theme has is
 * taken from the theme where it is used; these are the ones it does not have.
 */
object J3Palette {
  /** Added lines, and a thread that works. */
  val green = Shade(0x2E7D32, 0x7EC482)

  /** Removed lines, a failure, and Stop. */
  val red = Shade(0xC62828, 0xF08C8C)

  /** A thread that needs the user. */
  val amber = Shade(0x9A6700, 0xF2C55C)

  /** A finished turn that was not looked at. */
  val blue = Shade(0x2F5BD3, 0xA8C4FF)

  /** Text that is beside the point: counts, times, hints. */
  val dim = Shade(0x6C707E, 0x9DA0A8)

  /** The outline of a button and of a field. */
  val line = Shade(0xC9CCD6, 0x393B40)

  /** The ground of a raised part: the run widget. */
  val panel = Shade(0xFFFFFF, 0x1E1F22)

  /** The ground of a button of the title bar under the pointer. */
  val hover = Shade(0xEBECF0, 0x2B2D30)

  /** The ground and the text of the `worktree` mark beside a branch. */
  val markGround = Shade(0xDCE6FB, 0x25324D)
  val markText = Shade(0x2F5BD3, 0xA8C4FF)
}

/** [J3Palette] for Swing: each colour follows the theme by itself. */
object J3Colors {
  private fun of(shade: Shade) = JBColor(shade.light, shade.dark)

  val green: JBColor = of(J3Palette.green)
  val red: JBColor = of(J3Palette.red)
  val amber: JBColor = of(J3Palette.amber)
  val blue: JBColor = of(J3Palette.blue)
  val dim: JBColor = of(J3Palette.dim)
  val line: JBColor = of(J3Palette.line)
  val panel: JBColor = of(J3Palette.panel)
  val hover: JBColor = of(J3Palette.hover)
  val markGround: JBColor = of(J3Palette.markGround)
  val markText: JBColor = of(J3Palette.markText)
}
