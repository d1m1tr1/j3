package j3.ui.panel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.OutlinedButton
import j3.ui.SectionLabel
import j3.ui.chat.ContextBar
import org.jetbrains.jewel.ui.component.Text

class ThreadPanelActions(
  val openTerminal: () -> Unit = {},
  /** Opens the dialog "Project commands" for the thread. */
  val projectCommands: () -> Unit = {},
  val commit: () -> Unit = {},
  val gitLog: () -> Unit = {},
  val askUsage: () -> Unit = {},
  /** Shows what differs between the snapshot with this number and the folder now. */
  val compareSnapshot: (Int) -> Unit = {},
  /** Asks, and then puts the files back to the snapshot with this number. */
  val restoreSnapshot: (Int) -> Unit = {},
  /** Opens a prose file of the agent's setup as a tab, to be read. Calls the second argument when the file may not be opened any more. */
  val openSetupFile: (j3.setup.SetupFile, () -> Unit) -> Unit = { _, _ -> },
)

/** One fact as a row: what it is at the left, its value dim at the right. */
@Composable
private fun Fact(name: String, value: String) {
  Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(name)
    SelectionContainer(Modifier.weight(1f)) {
      Text(value, color = JewelTheme.globalColors.text.info, maxLines = 1, overflow = TextOverflow.StartEllipsis, textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth())
    }
  }
}

/** The Details tab for the selected thread: where it works, what it has used, and which agent runs it since when. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThreadPanel(state: ThreadPanelState?, actions: ThreadPanelActions = ThreadPanelActions(), setup: List<j3.setup.SetupGroupView> = emptyList()) {
  val colors = JewelTheme.globalColors
  // The blocks can be longer than the window: they scroll.
  Column(Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
    if (state == null) {
      Text("Open a thread to see where it works.", color = colors.text.info)
      return@Column
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      SectionLabel("Workspace")
      // The real path is the text, so selecting it copies something that works anywhere; only the drawing is cut, at the front.
      Fact(state.folderLabel, state.folder)
      state.branch?.let { Fact("Branch", it) }
      state.branchState?.let { Fact("Compared with ${it.base}", "${it.ahead} ahead · ${it.behind} behind") }
      state.worktreeNote?.let { Text(it, color = colors.text.info) }
      // The scripts of j3.json are run from the thread's tab; here they are named.
      quickActionsFact(state.scripts)?.let { Fact("Quick actions", it) }
      OutlinedButton(onClick = actions.openTerminal) { Text("Terminal") }
      state.problem?.let { Text(it, color = colors.text.error) }
      // A repository with no commands yet: one click to the dialog that finds and writes them. Nobody writes the file by hand.
      if (state.scripts.isEmpty() && !state.scratch) {
        Text(if (state.problem == null) "Set up project commands…" else "Project commands…", color = j3.ui.shadeColor(j3.ui.J3Palette.link), modifier = Modifier.clickable(onClick = actions.projectCommands))
      }
    }
    // Beside where the thread works: what its agent brings with it.
    AgentSetupSection(state.threadId, setup, actions.openSetupFile)
    if (state.usage.isNotEmpty() || state.context != null || state.usageCommand != null) {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionLabel("Usage")
        state.context?.let { ContextBar(it) }
        for (line in state.usage) Text(line)
        if (state.usage.isEmpty() && state.context == null) Text("Reported by the agent once it has answered a message.", color = colors.text.info)
        state.usageCommand?.let { command ->
          // The account's limits are the agent's to report: this sends its own command into the thread.
          OutlinedButton(onClick = actions.askUsage) { Text("Show account limits ($command)") }
        }
      }
    }
    state.snapshots?.let { SnapshotsView(state.threadId, it, actions) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      SectionLabel("Thread")
      Fact("Agent", state.agent)
      Fact("Started", state.started)
    }
  }
}

/** The thread's snapshots, newest first, and what can be done with the one that is picked. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SnapshotsView(threadId: String, section: SnapshotsSection, actions: ThreadPanelActions) {
  val colors = JewelTheme.globalColors
  // What the user picked, for this thread; the newest until then.
  var picked by remember(threadId) { mutableStateOf<Int?>(null) }
  val selected = selectedSnapshot(section, picked)
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    SectionLabel("Snapshots")
    section.note?.let { Text(it, color = colors.text.info) }
    Column {
      for (row in section.rows) {
        val mine = row.index == selected
        Row(
          Modifier.fillMaxWidth().background(if (mine) colors.borders.normal.copy(alpha = 0.35f) else Color.Transparent, RoundedCornerShape(4.dp))
            .clickable { picked = row.index }.padding(horizontal = 6.dp, vertical = 3.dp),
          horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(row.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
          Text(row.detail, color = colors.text.info, maxLines = 1)
        }
      }
    }
    if (section.older > 0) Text("${section.older} older ${if (section.older == 1) "snapshot is" else "snapshots are"} kept and not listed.", color = colors.text.info)
    if (selected != null) {
      FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = { actions.compareSnapshot(selected) }, enabled = section.whyNotCompare == null) { Text("Compare with now") }
        OutlinedButton(onClick = { actions.restoreSnapshot(selected) }, enabled = section.whyNotRestore == null) { Text("Restore files to this snapshot…") }
      }
      // One reason when both are off for the same one.
      for (why in listOfNotNull(section.whyNotCompare, section.whyNotRestore).distinct()) Text(why, color = colors.text.info)
    }
  }
}
