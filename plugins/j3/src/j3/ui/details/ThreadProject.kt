package j3.ui.details

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import j3.ui.chat.LineIcon
import j3.ui.kit.FOCUS_OFFSET_BUTTON
import j3.ui.kit.FittedPath
import j3.ui.kit.IconButtonSize
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitPress
import j3.ui.kit.partShown
import j3.ui.kit.rememberRowShown
import j3.ui.kit.sectionLabelSaid

private const val QUICK_COMMANDS = 2

private val branchMark = listOf(
  "M4 5v6M12 6c0 3.5-4 3-7 5.5",
  "M4 2a1.5 1.5 0 1 0 .01 0M4 11a1.5 1.5 0 1 0 .01 0M12 3a1.5 1.5 0 1 0 .01 0",
)

/** The working folder, its commands and the checkout that each command uses. */
@Composable
internal fun ThreadProject(space: Workspace, actions: DetailsActions, onFold: () -> Unit = {}) {
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(S.s1)) {
    ProjectHeading(space, actions, onFold)
    ProjectLocation(space)
    val resources = space.rows.filterNot { it.name in setOf("Workspace", "Folder", "Project", "Branch", "Place") }
    if (resources.isNotEmpty()) Facts(resources)
    space.note?.let { BasicText(it, style = Kit.type.body.copy(color = Kit.colors.warning)) }
    space.problem?.let { BasicText(it, style = Kit.type.body.copy(color = Kit.colors.danger)) }
    ProjectCommands(space, actions)
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProjectHeading(space: Workspace, actions: DetailsActions, onFold: () -> Unit) {
  val project = space.rows.firstOrNull { it.name == "Project" }
  val place = space.rows.firstOrNull { it.name == "Place" }
  val branch = space.rows.firstOrNull { it.name == "Branch" }?.value ?: space.checkoutBranch
    ?: place?.dim?.takeIf { it.startsWith("· ") }?.removePrefix("· ")
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    GlyphButton(sectionLabelSaid(BlockId.WORKSPACE.title, null, true), chevronDown, box = IconButtonSize.Row.px.dp, onClick = onFold)
    FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(S.s2)) {
      if (project != null) {
        Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(S.s1_5)) {
          project.dot?.let { Box(Modifier.size(Kit.size.dot.dp).background(Kit.colors.projects[it], CircleShape)) }
          KitTooltip(project.value) {
            BasicText(project.value, style = Kit.type.bodyStrong.copy(color = Kit.colors.ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
      }
      if (branch != null) {
        Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(S.s1)) {
          LineIcon(branchMark, Kit.colors.inkMuted)
          FittedPath(branch, Kit.type.body.copy(color = Kit.colors.ink))
        }
      }
      if (place != null) {
        BasicText(place.value, Modifier.align(Alignment.CenterVertically), style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
      }
    }
    GlyphButton(detailsText("project.terminal"), terminalGlyph, onClick = actions.openTerminal)
    GlyphButton(detailsText("project.folder"), folderGlyph, onClick = actions.showFolder)
    GlyphButton(detailsText("project.copy"), copyGlyph, onClick = actions.copyPath)
  }
}

@Composable
private fun ProjectLocation(space: Workspace) {
  val workspace = space.rows.firstOrNull { it.name == "Workspace" }
  val folder = space.rows.firstOrNull { it.name == "Folder" }
  val branch = space.rows.firstOrNull { it.name == "Branch" }
  val muted = Kit.type.secondary.copy(color = Kit.colors.inkMuted)
  if (branch != null && branch.dim.isNotEmpty()) BasicText(branch.dim, style = muted)
  if (folder != null || workspace != null) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
      val stack = folder != null && workspace != null && maxWidth < (Kit.px.body.size * 20).dp
      val maxLabel = if (folder == null || stack) maxWidth else maxWidth / 3
      @Composable fun workspaceLabel() {
        if (workspace == null) return
        Row(Modifier.widthIn(max = maxLabel), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(S.s1)) {
          val ink = Kit.colors.inkMuted
          Canvas(Modifier.size(Kit.size.icon.dp)) { stackGlyph(ink) }
          KitTooltip("${workspace.name} · ${workspace.value}") {
            BasicText(workspace.value, style = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
      }
      @Composable fun folderLabel() {
        if (folder != null) FittedPath(folder.value, Kit.type.code.copy(color = Kit.colors.inkMuted), folder.tip ?: folder.value)
      }
      if (stack) {
        Column(verticalArrangement = Arrangement.spacedBy(S.s1)) {
          folderLabel()
          workspaceLabel()
        }
      }
      else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
          if (folder != null) Box(Modifier.weight(1f)) { folderLabel() }
          workspaceLabel()
        }
      }
    }
  }
  if (workspace != null && workspace.dim.isNotBlank()) BasicText(workspace.dim.removePrefix("· "), style = muted)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProjectCommands(space: Workspace, actions: DetailsActions) {
  if (space.commands.isEmpty()) {
    if (space.canSetUp && (space.commandsNote != null || space.problem != null)) {
      FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s2)) {
        space.commandsNote?.let { BasicText(it, style = Kit.type.secondary.copy(color = Kit.colors.inkMuted)) }
        LinkText(detailsText(if (space.problem == null) "project.setup" else "project.edit"), onClick = actions.setUpCommands)
      }
    }
    return
  }
  var expanded by remember(space.folder) { mutableStateOf(false) }
  FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalArrangement = Arrangement.spacedBy(S.s1)) {
    for ((index, row) in space.commands.withIndex()) {
      if (expanded || row.terminal != null || index < QUICK_COMMANDS) CommandButton(row, actions)
    }
    Box(Modifier.align(Alignment.CenterVertically)) {
      LinkText(detailsText(if (expanded) "project.hideCommands" else "project.commands"), small = true) { expanded = !expanded }
    }
  }
  if (expanded) {
    for (row in space.commands) {
      BasicText(row.name, style = Kit.type.bodyStrong.copy(color = Kit.colors.ink))
      BasicText(row.command, style = Kit.type.code.copy(color = Kit.colors.inkMuted))
    }
  }
}

@Composable
private fun CommandButton(row: CommandRow, actions: DetailsActions) {
  val running = row.terminal != null
  val label = detailsText(if (running) "project.stop" else "project.run").format(row.name)
  val state = rememberRowShown()
  val shown = state.partShown()
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val ink = if (running) Kit.colors.danger else Kit.colors.success
  val background = if (shown.hovered || shown.pressed) Kit.colors.selection else Kit.colors.surfaceControl
  KitTooltip("$label\n${row.command}") {
    Row(
      Modifier.height(Kit.size.controlH.dp).kitFocusRing(shown.ring, shape, FOCUS_OFFSET_BUTTON).background(background, shape)
        .kitPress(state, label, Role.Button, true, { if (running) actions.stopCommand(row) else actions.runCommand(row) })
        .padding(horizontal = S.s2),
      horizontalArrangement = Arrangement.spacedBy(S.s1), verticalAlignment = Alignment.CenterVertically,
    ) {
      Canvas(Modifier.size(Kit.size.icon.dp)) { if (running) stopSquare(ink) else runTriangle(ink) }
      BasicText(row.name, style = Kit.type.body.copy(color = Kit.colors.ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}
