package j3.ui

import com.intellij.ui.JBColor
import java.awt.Color

/**
 * The colours j3 names itself, with the values of the boards for the dark theme. A colour that the theme has is
 * taken from the theme where it is used; these are the ones it does not have.
 */
object J3Colors {
  /** Added lines, and a thread that works. */
  val green: JBColor = JBColor(0x2E7D32, 0x7EC482)

  /** Removed lines, a failure, and Stop. */
  val red: JBColor = JBColor(0xC62828, 0xF08C8C)

  /** A thread that needs the user. */
  val amber: JBColor = JBColor(0x9A6700, 0xF2C55C)

  /** A finished turn that was not looked at. */
  val blue: JBColor = JBColor(0x2F5BD3, 0xA8C4FF)

  /** Text that is beside the point: counts, times, hints. */
  val dim: JBColor = JBColor(0x6C707E, 0x9DA0A8)

  /** The outline of a button and of a field. */
  val line: JBColor = JBColor(0xC9CCD6, 0x393B40)

  /** The ground of a raised part: the run widget, a tab that is in front. */
  val panel: JBColor = JBColor(0xFFFFFF, 0x1E1F22)

  /** The ground of a button of the title bar under the pointer. */
  val hover: JBColor = JBColor(0xEBECF0, 0x2B2D30)

  /** The ground and the text of the `worktree` mark beside a branch. */
  val markGround: JBColor = JBColor(0xDCE6FB, 0x25324D)
  val markText: JBColor = JBColor(0x2F5BD3, 0xA8C4FF)

  /** [color] for Compose. */
  fun compose(color: Color): androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color(color.rgb)
}
