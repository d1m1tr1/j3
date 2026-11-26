package j3.ui.panel

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import j3.actions.ProjectScript
import j3.changes.ChangeKind
import j3.changes.FileChange
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text

class ThreadPanelActions(
  val openTerminal: () -> Unit = {},
  val runScript: (ProjectScript) -> Unit = {},
  val openChange: (FileChange) -> Unit = {},
  val commit: () -> Unit = {},
  val gitLog: () -> Unit = {},
  val askUsage: () -> Unit = {},
)

/** The right-hand panel for the selected thread: where it works, its branch, and the project's scripts. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThreadPanel(state: ThreadPanelState?, actions: ThreadPanelActions = ThreadPanelActions()) {
  val colors = JewelTheme.globalColors
  Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
    if (state == null) {
      Text("Open a thread to see where it works.", color = colors.text.info)
      return@Column
    }
    Text(state.title, fontWeight = FontWeight.Bold)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(state.folderLabel, color = colors.text.info)
      SelectionContainer { Text(state.folder) }
      state.branch?.let { Text("Branch $it", color = colors.text.info) }
      state.worktreeNote?.let { Text(it, color = colors.text.info) }
    }
    // A thread with no project has no repository: nothing to list, commit or look up in a log.
    if (!state.scratch) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text("Changes since start", color = colors.text.info)
      if (state.changesSummary.isNotEmpty()) {
        Text(state.changesSummary, color = if (state.changesProblem) colors.text.error else colors.text.normal)
      }
      for (change in state.changes) {
        Row(Modifier.fillMaxWidth().clickable { actions.openChange(change) }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
          // A dot marks a file that still has something uncommitted.
          Text(if (change.committed) "  " else "● ", color = colors.text.info)
          Text(change.path, maxLines = 1, overflow = TextOverflow.StartEllipsis, modifier = Modifier.weight(1f))
          val tag = when {
            change.binary -> "binary"
            change.kind == ChangeKind.ADDED -> "new +${change.added}"
            change.kind == ChangeKind.DELETED -> "deleted"
            else -> "+${change.added} −${change.removed}"
          }
          Text("  $tag", color = colors.text.info)
        }
      }
      FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = actions.commit) { Text("Commit…") }
        OutlinedButton(onClick = actions.gitLog) { Text("Git log") }
      }
    }
    if (state.usage.isNotEmpty() || state.usageCommand != null) {
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Usage", color = colors.text.info)
        for (line in state.usage) Text(line)
        if (state.usage.isEmpty()) Text("Reported by the agent once it has answered a message.", color = colors.text.info)
        state.usageCommand?.let { command ->
          // The account's limits are the agent's to report: this sends its own command into the thread.
          OutlinedButton(onClick = actions.askUsage) { Text("Show account limits ($command)") }
        }
      }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text("Run", color = colors.text.info)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = actions.openTerminal) { Text("Open terminal") }
        for (script in state.scripts) {
          OutlinedButton(onClick = { actions.runScript(script) }) { Text(script.name) }
        }
      }
      state.problem?.let { Text(it, color = colors.text.error) }
      if (state.scripts.isEmpty() && state.problem == null && !state.scratch) {
        Text("Add a j3.json to the repository to get buttons for setup, dev and test commands.", color = colors.text.info)
      }
    }
  }
}
