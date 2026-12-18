package j3.ui.kit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import j3.ui.quietRowSaid

/** A section label's room above and under it, in px: 8 and 4 (bundle.css). */
const val SECTION_TOP = KitSpace.s2
const val SECTION_BOTTOM = KitSpace.s1

/** The tone of a section label: quiet, or `warning` for "Needs you". */
enum class SectionTone { Quiet, Warning }

/**
 * A section label's look: `secondary` words in `inkMuted` (or `warning`); a label that folds is `ink` on
 * `surfaceControl` under the pointer (High Contrast: an outline), as the drawing has it.
 */
fun sectionLabelLook(tone: SectionTone, hovered: Boolean, colors: KitColors): PartLook {
  val ink = if (tone == SectionTone.Warning) colors.warning else colors.inkMuted
  return when {
    hovered && colors.hoverOutline != null -> PartLook(androidx.compose.ui.graphics.Color.Transparent, colors.hoverOutline, if (tone == SectionTone.Warning) ink else colors.ink)
    hovered -> PartLook(colors.surfaceControl, null, if (tone == SectionTone.Warning) ink else colors.ink)
    else -> PartLook(androidx.compose.ui.graphics.Color.Transparent, null, ink)
  }
}

/** What a section label says: its text, its count, and expanded or collapsed when it folds ("Documents, 43, expanded"). */
fun sectionLabelSaid(text: String, count: Int?, expanded: Boolean?): String = quietRowSaid(text, "", count?.toString().orEmpty(), expanded)

/**
 * A section label: [text] in `secondary`, `inkMuted` (or `warning` for [SectionTone.Warning]), sentence case, padding
 * 8 over and 4 under; a [count] after it in `inkMuted`; with [onToggle], a 12 fold chevron when [expanded] is
 * given and [chevron] is on (the label still says expanded or collapsed without it), and the keys of a row (Enter and Space fold it, on key up). In a [KitList], [inList] is what the list shows of
 * the head: the list has its keys, and the words stand `s2` in, as the rows' do.
 */
@Composable
fun SectionLabel(
  text: String, modifier: Modifier = Modifier, tone: SectionTone = SectionTone.Quiet, count: Int? = null, expanded: Boolean? = null, onToggle: (() -> Unit)? = null,
  inList: RowShown? = null, chevron: Boolean = true,
  summary: String = "", trailing: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null,
) {
  val colors = Kit.colors
  val state = rememberRowShown()
  val own = state.shown()
  val shown = inList?.copy(over = own.over) ?: own
  val look = sectionLabelLook(tone, onToggle != null && shown.over, colors)
  val ink = look.ink
  val shape = androidx.compose.foundation.shape.RoundedCornerShape(KitRadius.dp.control)
  var line = modifier.fillMaxWidth()
  if (onToggle != null || inList != null) line = line.kitFocusRing(shown.ring, shape).partFrame(look, shape)
  val said = sectionLabelSaid(text, count, expanded) + if (summary.isBlank()) "" else ", $summary"
  line = if (inList != null) line.kitListRowBehaviour(state, said, null, onToggle).padding(start = KitSpace.dp.s2, end = KitSpace.dp.s2)
  else line.kitRowBehaviour(state, said, null, onToggle)
  line = line.padding(top = SECTION_TOP.dp, bottom = SECTION_BOTTOM.dp)
  Row(line, horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1), verticalAlignment = Alignment.CenterVertically) {
    if (onToggle != null && expanded != null && chevron) FoldChevron(expanded, ink)
    BasicText(text, style = Kit.type.secondary.copy(color = ink), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    if (count != null) BasicText(count.toString(), style = Kit.type.secondaryTnum.copy(color = colors.inkMuted), maxLines = 1)
    trailing?.invoke(this)
  }
}
