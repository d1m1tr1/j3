package j3.ui.kit

import androidx.compose.ui.unit.sp
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.UIUtil
import java.awt.Color
import java.awt.Font
import java.awt.font.TextAttribute

/** At this window width leave room for the running thread and its Stop button. */
internal const val COMPACT_TITLE_WIDTH = 720

/** Swing supplies an already scaled Appearance font. Compute the kit's steps in logical units and scale each step once. */
internal class KitSwingType(font: Font = UIUtil.getLabelFont()) {
  private val scale = JBUIScale.scale(1f)
  private val type = kitType(appearanceBase((font.size2D / scale).sp))
  val sizes: KitSizes = kitSize(type)
  val body: Font = font.deriveFont(Font.PLAIN)
  val secondary: Font = body.deriveFont(type.secondary.size * scale)
  val title: Font = body.deriveFont(Font.BOLD, type.title.size * scale)
  val bodyStrong: Font = body.deriveFont(mapOf(TextAttribute.WEIGHT to TextAttribute.WEIGHT_SEMIBOLD))
  val badge: Font = body.deriveFont(mapOf(TextAttribute.WEIGHT to TextAttribute.WEIGHT_MEDIUM, TextAttribute.SIZE to type.badge.size * scale))
}

/** A Swing surface can have a different theme from its parent. Resolve the token for that surface. */
internal fun swingColor(token: KitColor, dark: Boolean): Color = Color(token.of(dark))
