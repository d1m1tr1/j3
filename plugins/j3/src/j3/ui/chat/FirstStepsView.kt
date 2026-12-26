package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import j3.projects.CloneTabState
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip
import org.jetbrains.jewel.ui.component.Text

/** What the first steps do in the window: each is the user's click and none of them starts an agent. */
class FirstStepsActions(
  val step: (Step) -> Unit = {},
  val found: (FoundLink) -> Unit = {},
  /** Asks before `git init`; true when the user said yes. */
  val confirmInitGit: () -> Boolean = { false },
)

/** A small button with an outline, as the boards draw `Cancel`, `Initialise git…` and `Start after clone`; [pressed] fills it. */
@Composable
internal fun SmallButton(label: String, tip: String?, pressed: Boolean = false, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  val shape = RoundedCornerShape(KitRadius.dp.card)
  val ground = when {
    pressed -> Kit.colors.selection
    hovered -> Kit.colors.surfaceControl
    else -> Color.Transparent
  }
  val button: @Composable () -> Unit = {
    Box(Modifier.clip(shape).background(ground).border(KitSpace.stroke, Kit.colors.borderStrong, shape).hoverable(source).clickable(onClick = onClick)
          .padding(horizontal = S.s3, vertical = S.s1)) {
      Text(label, maxLines = 1, softWrap = false)
    }
  }
  if (tip == null) button() else KitTooltip(tip) { button() }
}

/** The line of a clone that runs, with Cancel; or of one that failed or was cancelled, with Try again (board `Clone`). */
@Composable
internal fun CloneCard(clone: CloneTabState, cancel: () -> Unit, retry: () -> Unit) {
  val shape = RoundedCornerShape(KitRadius.dp.popup)
  Column(Modifier.fillMaxWidth().border(KitSpace.stroke, Kit.colors.border, shape).padding(horizontal = S.s3, vertical = S.s2), verticalArrangement = Arrangement.spacedBy(S.s2)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s2)) {
      val problem = clone.problem
      if (problem != null) Text(problem, color = Kit.colors.danger, modifier = Modifier.weight(1f))
      else Text(buildAnnotatedString {
        val progress = clone.progress
        append(progress?.phase ?: "Cloning")
        val rest = listOfNotNull(progress?.percent?.let { "$it%" }, progress?.size)
        if (rest.isNotEmpty()) withStyle(SpanStyle(color = Kit.colors.inkMuted)) { append(" · " + rest.joinToString(" · ")) }
      }, modifier = Modifier.weight(1f))
      if (problem != null) SmallButton("Try again", "Clone the repository again into the same folder", onClick = retry)
      else SmallButton("Cancel", "Stop the clone; the prompt stays", onClick = cancel)
    }
    if (clone.problem == null) {
      val percent = clone.progress?.percent ?: 0
      j3.ui.kit.Meter(percent / 100f, "Cloning $percent%")
    }
    Text("Nothing from the repository is run: no hooks, no setup scripts, no submodules.", color = Kit.colors.inkMuted, style = Kit.type.secondary)
  }
}

/** The amber line of a folder without git, with `Initialise git…` (board `Plain`). */
@Composable
internal fun NoGitLine(problem: String?, missing: Boolean = false, initGit: () -> Unit) {
  val shape = RoundedCornerShape(KitRadius.dp.popup)
  val mark = Kit.colors.warning
  Column(Modifier.fillMaxWidth().background(firstStepsWarningGround(Kit.colors), shape).border(KitSpace.stroke, Kit.colors.warning.copy(alpha = 0.4f), shape).padding(horizontal = S.s3, vertical = S.s2),
         verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s2)) {
      androidx.compose.foundation.Canvas(Modifier.width(S.s4).height(S.s4)) {
        // The board's mark, on its grid of 24.
        val unit = size.width / 24f
        drawCircle(mark, radius = 9 * unit, center = Offset(12 * unit, 12 * unit), style = androidx.compose.ui.graphics.drawscope.Stroke(1.8f * unit))
        drawLine(mark, Offset(12 * unit, 8 * unit), Offset(12 * unit, 13 * unit), strokeWidth = 1.8f * unit, cap = StrokeCap.Round)
        drawLine(mark, Offset(12 * unit, 16 * unit), Offset(12.01f * unit, 16 * unit), strokeWidth = 1.8f * unit, cap = StrokeCap.Round)
      }
      Text(if (missing) NO_GIT_PROGRAM_LINE else NO_GIT_LINE, modifier = Modifier.weight(1f))
      if (missing) SmallButton("Get Git", "Opens git-scm.com in your browser.", onClick = initGit)
      else SmallButton("Initialise git…", "Runs git init in this folder. No commit is made.", onClick = initGit)
    }
    if (problem != null) Text(problem, color = Kit.colors.danger)
  }
}

@Composable
private fun SectionHead(text: String) {
  Text(text, style = Kit.type.secondary, color = Kit.colors.inkMuted)
}

/** "First steps": each fills the prompt or opens a window. */
@Composable
private fun ColumnScope.FirstStepsColumn(rows: List<StepRow>, onStep: (Step) -> Unit) {
  SectionHead("First steps")
  val shape = RoundedCornerShape(KitRadius.dp.popup)
  for (row in rows) {
    val source = remember(row.step) { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    KitTooltip(row.tip) {
      Column(Modifier.fillMaxWidth().clip(shape).background(if (hovered) Kit.colors.surfaceControl else Color.Transparent).border(KitSpace.stroke, Kit.colors.border, shape)
               .hoverable(source).clickable { onStep(row.step) }.padding(horizontal = S.s2, vertical = S.s2)) {
        Text(row.title)
        Text(buildAnnotatedString {
          for (span in row.line) {
            if (span.mono) withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(span.text) } else append(span.text)
          }
        }, color = Kit.colors.inkMuted, fontSize = Kit.type.secondary.fontSize)
      }
    }
  }
}

/** "What j3 found": names and counts, a line with more behind it a link to the window that shows it. */
@Composable
private fun ColumnScope.FoundColumn(rows: List<FoundRow>, onLink: (FoundLink) -> Unit) {
  SectionHead("What j3 found")
  val dim = Kit.colors.inkMuted
  val link = Kit.colors.link
  Column(verticalArrangement = Arrangement.spacedBy(S.s1)) {
    for (row in rows) Row(horizontalArrangement = Arrangement.spacedBy(S.s2)) {
      Text(row.label, color = dim, modifier = Modifier.width(S.s8 * 3), maxLines = 1)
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
    Column(verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
      SectionHead("What j3 found")
      Text("Shown here when the clone is done: repositories, agent setup, commands.", color = Kit.colors.inkMuted)
    }
    return
  }
  if (look == null) return
  if (first.gitMissing) NoGitLine(null, missing = true) { com.intellij.ide.BrowserUtil.browse(GET_GIT_PAGE) }
  else if (knownWithoutGit(look)) NoGitLine(first.initProblem) { if (actions.confirmInitGit()) initGit() }
  androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
    val rows = firstStepRows(look)
    val found = foundRows(look, j3.projects.homeAsTilde(j3.J3Paths.worktrees().toString()))
    if (maxWidth < (Kit.px.body.size * 38).dp) {
      Column(verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
        FirstStepsColumn(rows, actions.step)
        FoundColumn(found, actions.found)
      }
    }
    else Row(horizontalArrangement = Arrangement.spacedBy(S.s6)) {
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(S.s1_5)) { FirstStepsColumn(rows, actions.step) }
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(S.s1_5)) { FoundColumn(found, actions.found) }
    }
  }
}

/** The last line of the tab of a project just added. */
@Composable
internal fun FirstStepsFoot(first: FirstStepsState) {
  Text(if (first.clone != null) "If the clone fails, the prompt stays here and the line above says why, with Try again." else RAN_NOTHING,
       color = Kit.colors.inkMuted, style = Kit.type.secondary)
}
