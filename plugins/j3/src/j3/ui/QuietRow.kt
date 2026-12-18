package j3.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import j3.ui.chat.LineIcon
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitRow
import j3.ui.kit.KitSizes
import j3.ui.kit.KitSpace
import j3.ui.kit.KitTooltip
import j3.ui.kit.kitType

/** The default dimensions for drawings. The live row uses the current appearance size. */
object QuietRowLook {
  const val HEIGHT = KitSizes.ROW1
  const val CORNER = KitRadius.control
  const val PAD = KitSpace.s2
  const val GAP = KitSpace.s2
  const val ICON = KitSizes.ICON
  val NAME = kitType().body.size
  val SMALL = kitType().secondary.size
}

/** The tone of the fact of a [QuietRow]: quiet, something that runs, a wait for the user, a failure. */
enum class RowFact { QUIET, LIVE, ASK, FAILED }

/**
 * What a screen reader hears: the name, the tail and the fact, with ", " between those that are not empty. After them it
 * hears `expanded` or `collapsed`. With [expanded] null the row says neither.
 */
fun quietRowSaid(name: String, tail: String, fact: String, expanded: Boolean? = null): String =
  listOf(name, tail, fact, when (expanded) { true -> "expanded"; false -> "collapsed"; null -> "" }).filter { it.isNotEmpty() }.joinToString(", ")

/** A kit row with an optional icon, tooltip and background for a live task. */
@Composable
fun QuietRow(
  icon: List<String>?, name: String, modifier: Modifier = Modifier, tail: String = "", fact: String = "", factTone: RowFact = RowFact.QUIET,
  strong: Boolean = true, live: Boolean = false, tip: String? = null,
  /** Drawn in place of the fact while the pointer or the keyboard focus is on the row. */ actions: (@Composable RowScope.() -> Unit)? = null,
  trailing: (@Composable RowScope.() -> Unit)? = null, lead: (@Composable () -> Unit)? = null, expanded: Boolean? = null, onMenu: (() -> Unit)? = null,
  onClick: (() -> Unit)? = null,
) {
  QuietRow(icon, AnnotatedString(name), modifier, AnnotatedString(tail), fact, factTone, strong, live, tip, actions, trailing, lead, expanded, onMenu, onClick)
}

/** [QuietRow] whose [name] and [tail] can hold styled spans, for example a span in a monospace font. */
@Composable
fun QuietRow(
  icon: List<String>?, name: AnnotatedString, modifier: Modifier = Modifier, tail: AnnotatedString = AnnotatedString(""), fact: String = "",
  factTone: RowFact = RowFact.QUIET, strong: Boolean = true, live: Boolean = false, tip: String? = null,
  actions: (@Composable RowScope.() -> Unit)? = null, trailing: (@Composable RowScope.() -> Unit)? = null, lead: (@Composable () -> Unit)? = null,
  expanded: Boolean? = null, onMenu: (() -> Unit)? = null, onClick: (() -> Unit)? = null,
) {
  val ground = Kit.colors.successSurface
  val base = if (live && ground != null) modifier.background(ground, RoundedCornerShape(KitRadius.dp.control)) else modifier
  val mark: (@Composable () -> Unit)? = when {
    lead != null -> lead
    icon != null -> ({ LineIcon(icon, Kit.colors.inkMuted, size = Kit.size.icon.toFloat()) })
    else -> null
  }
  val content: @Composable () -> Unit = {
    KitRow(
      name, base, mark, tail, fact, factTone, strong = strong, expanded = expanded,
      actions = actions, trailing = trailing, onMenu = onMenu, onClick = onClick,
    )
  }
  if (tip == null) content() else KitTooltip(tip, content = content)
}

/** The widths a quiet row gives its parts, in pixels. [row] is the width of the whole row. */
data class QuietWidths(val row: Int, val name: Int, val tail: Int, val end: Int)

/**
 * The widths of the parts of a [QuietRow], as board `Panels` shares them. [room] is the width inside the paddings, or
 * null when it is unbounded. A part that is absent wants 0. A gap stands only between two parts that are drawn. The
 * end keeps its width, but it never takes the room of the icon. The name then has its width, up to all the room that
 * is left. The tail has what the name leaves, and it is not drawn when that is less than [tailMin].
 */
fun quietRowWidths(room: Int?, icon: Int, gap: Int, name: Int, tail: Int, end: Int, tailMin: Int): QuietWidths {
  if (room == null) {
    val parts = listOf(icon, name, tail, end).filter { it > 0 }
    return QuietWidths(parts.sum() + gap * maxOf(parts.size - 1, 0), name, tail, end)
  }
  val iconRoom = if (icon > 0) icon + gap else 0
  val endWidth = end.coerceAtMost(room - iconRoom).coerceAtLeast(0)
  val left = (room - iconRoom - if (endWidth > 0) endWidth + gap else 0).coerceAtLeast(0)
  val nameWidth = name.coerceAtMost(left)
  val tailRoom = (left - if (nameWidth > 0) nameWidth + gap else 0).coerceAtLeast(0)
  val tailWidth = tail.coerceAtMost(tailRoom).takeIf { it >= tailMin || it == tail } ?: 0
  return QuietWidths(maxOf(room, 0), nameWidth, tailWidth, endWidth)
}
