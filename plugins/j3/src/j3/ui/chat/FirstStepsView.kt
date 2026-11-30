package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import j3.projects.CloneTabState
import j3.ui.J3Palette
import j3.ui.shadeColor
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

/** What the first steps do in the window: each is the user's click and none of them starts an agent. */
class FirstStepsActions(
  val step: (Step) -> Unit = {},
  val found: (FoundLink) -> Unit = {},
  /** Asks before `git init`; true when the user said yes. */
  val confirmInitGit: () -> Boolean = { false },
)

/** The head of a new-thread tab of a project just added: where the agent will work (boards `Main`, `Plain`, `Clone`). */
@Composable
internal fun FirstStepsHead(first: FirstStepsState) {
  val dim = shadeColor(J3Palette.dim)
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text("What should the agent do in ${first.name}?", fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold)
    val lead = when {
      first.clone != null -> "Cloning into "
      first.added != null -> "${first.added} · "
      else -> ""
    }
    Text(buildAnnotatedString {
      withStyle(SpanStyle(color = dim)) { append(lead) }
      withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = shadeColor(J3Palette.soft))) { append(first.folder) }
    })
  }
}

/** A small button with an outline, as the boards draw `Cancel`, `Initialise git…` and `Start after clone`; [pressed] fills it. */
@Composable
internal fun SmallButton(label: String, tip: String?, pressed: Boolean = false, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  val shape = RoundedCornerShape(6.dp)
  val ground = when {
    pressed -> j3.ui.themeColor(j3.ui.ThemeKeys.SELECTION, J3Palette.selection)
    hovered -> shadeColor(J3Palette.hover)
    else -> Color.Transparent
  }
  val button: @Composable () -> Unit = {
    Box(Modifier.clip(shape).background(ground).border(1.dp, shadeColor(J3Palette.strongLine), shape).hoverable(source).clickable(onClick = onClick)
          .padding(horizontal = if (pressed) 12.dp else 10.dp, vertical = 3.dp)) {
      Text(label, maxLines = 1, softWrap = false)
    }
  }
  if (tip == null) button() else Tooltip(tooltip = { Text(tip) }) { button() }
}

/** The line of a clone that runs, with Cancel; or of one that failed or was cancelled, with Try again (board `Clone`). */
@Composable
internal fun CloneCard(clone: CloneTabState, cancel: () -> Unit, retry: () -> Unit) {
  val shape = RoundedCornerShape(8.dp)
  Column(Modifier.fillMaxWidth().border(1.dp, shadeColor(J3Palette.line), shape).padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      val problem = clone.problem
      if (problem != null) Text(problem, color = j3.ui.statusColor(j3.ui.ThreadStatus.FAILED), modifier = Modifier.weight(1f))
      else Text(buildAnnotatedString {
        val progress = clone.progress
        append(progress?.phase ?: "Cloning")
        val rest = listOfNotNull(progress?.percent?.let { "$it%" }, progress?.size)
        if (rest.isNotEmpty()) withStyle(SpanStyle(color = shadeColor(J3Palette.dim))) { append(" · " + rest.joinToString(" · ")) }
      }, modifier = Modifier.weight(1f))
      if (problem != null) SmallButton("Try again", "Clone the repository again into the same folder", onClick = retry)
      else SmallButton("Cancel", "Stop the clone; the prompt stays", onClick = cancel)
    }
    if (clone.problem == null) {
      val percent = clone.progress?.percent ?: 0
      val track = shadeColor(J3Palette.line)
      val fill = shadeColor(J3Palette.link)
      androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(4.dp)) {
        val y = size.height / 2
        drawLine(track, Offset(y, y), Offset(size.width - y, y), strokeWidth = size.height, cap = StrokeCap.Round)
        if (percent > 0) drawLine(fill, Offset(y, y), Offset(y + (size.width - 2 * y) * percent / 100f, y), strokeWidth = size.height, cap = StrokeCap.Round)
      }
    }
    Text("Nothing from the repository is run: no hooks, no setup scripts, no submodules.", color = shadeColor(J3Palette.disabledText), fontSize = 12.sp)
  }
}

/** The amber line of a folder without git, with `Initialise git…` (board `Plain`). */
@Composable
internal fun NoGitLine(problem: String?, initGit: () -> Unit) {
  val shape = RoundedCornerShape(8.dp)
  val mark = shadeColor(J3Palette.warnMark)
  Column(Modifier.fillMaxWidth().background(shadeColor(J3Palette.warnGround), shape).border(1.dp, shadeColor(J3Palette.warnLine), shape).padding(horizontal = 12.dp, vertical = 9.dp),
         verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      androidx.compose.foundation.Canvas(Modifier.width(16.dp).height(16.dp)) {
        // The board's mark, on its grid of 24.
        val unit = size.width / 24f
        drawCircle(mark, radius = 9 * unit, center = Offset(12 * unit, 12 * unit), style = androidx.compose.ui.graphics.drawscope.Stroke(1.8f * unit))
        drawLine(mark, Offset(12 * unit, 8 * unit), Offset(12 * unit, 13 * unit), strokeWidth = 1.8f * unit, cap = StrokeCap.Round)
        drawLine(mark, Offset(12 * unit, 16 * unit), Offset(12.01f * unit, 16 * unit), strokeWidth = 1.8f * unit, cap = StrokeCap.Round)
      }
      Text(NO_GIT_LINE, modifier = Modifier.weight(1f))
      SmallButton("Initialise git…", "Runs git init in this folder. No commit is made.", onClick = initGit)
    }
    if (problem != null) Text(problem, color = j3.ui.statusColor(j3.ui.ThreadStatus.FAILED))
  }
}

@Composable
private fun SectionHead(text: String) {
  Text(text, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.66.sp, color = shadeColor(J3Palette.dim))
}

/** "First steps": each fills the prompt or opens a window. */
@Composable
private fun ColumnScope.FirstStepsColumn(rows: List<StepRow>, onStep: (Step) -> Unit) {
  SectionHead("FIRST STEPS")
  val shape = RoundedCornerShape(8.dp)
  for (row in rows) {
    val source = remember(row.step) { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    Tooltip(tooltip = { Text(row.tip) }) {
      Column(Modifier.fillMaxWidth().clip(shape).background(if (hovered) shadeColor(J3Palette.hover) else Color.Transparent).border(1.dp, shadeColor(J3Palette.line), shape)
               .hoverable(source).clickable { onStep(row.step) }.padding(horizontal = 10.dp, vertical = 8.dp)) {
        Text(row.title)
        Text(buildAnnotatedString {
          for (span in row.line) {
            if (span.mono) withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(span.text) } else append(span.text)
          }
        }, color = shadeColor(J3Palette.dim), fontSize = 12.sp)
      }
    }
  }
}

/** "What j3 found": names and counts, a line with more behind it a link to the window that shows it. */
@Composable
private fun ColumnScope.FoundColumn(rows: List<FoundRow>, onLink: (FoundLink) -> Unit) {
  SectionHead("WHAT J3 FOUND")
  val dim = shadeColor(J3Palette.dim)
  val link = shadeColor(J3Palette.link)
  Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
    for (row in rows) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(row.label, color = dim, modifier = Modifier.width(96.dp), maxLines = 1)
      val target = row.link
      Text(buildAnnotatedString {
        withStyle(SpanStyle(color = when { target != null -> link; row.dim -> dim; else -> Color.Unspecified })) { append(row.text) }
        row.detail?.let { withStyle(SpanStyle(color = dim)) { append(" $it") } }
      }, modifier = if (target != null) Modifier.clickable { onLink(target) } else Modifier, maxLines = 2)
    }
  }
}

/** Under the box of a project just added: the amber line, First steps and What j3 found, and the last line (boards `Main`, `Plain`, `Clone`). */
@Composable
internal fun FirstStepsBlock(first: FirstStepsState, initGit: () -> Unit, actions: FirstStepsActions) {
  val look = first.look
  if (first.clone != null) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      SectionHead("WHAT J3 FOUND")
      Text("Shown here when the clone is done: repositories, agent setup, commands.", color = shadeColor(J3Palette.dim))
    }
    return
  }
  if (look == null) return
  if (knownWithoutGit(look)) NoGitLine(first.initProblem) { if (actions.confirmInitGit()) initGit() }
  Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) { FirstStepsColumn(firstStepRows(look), actions.step) }
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      FoundColumn(foundRows(look, j3.projects.homeAsTilde(j3.J3Paths.worktrees().toString())), actions.found)
    }
  }
}

/** The last line of the tab of a project just added. */
@Composable
internal fun FirstStepsFoot(first: FirstStepsState) {
  Text(if (first.clone != null) "If the clone fails, the prompt stays here and the line above says why, with Try again." else RAN_NOTHING,
       color = shadeColor(J3Palette.disabledText), fontSize = 12.sp)
}
