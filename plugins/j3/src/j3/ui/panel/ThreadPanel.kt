package j3.ui.panel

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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import j3.actions.ProjectScript
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.OutlinedButton
import j3.ui.SectionLabel
import j3.ui.chat.ContextBar
import org.jetbrains.jewel.ui.component.Text

class ThreadPanelActions(
  val openTerminal: () -> Unit = {},
  val runScript: (ProjectScript) -> Unit = {},
  val commit: () -> Unit = {},
  val gitLog: () -> Unit = {},
  val askUsage: () -> Unit = {},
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
fun ThreadPanel(state: ThreadPanelState?, actions: ThreadPanelActions = ThreadPanelActions()) {
  val colors = JewelTheme.globalColors
  Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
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
      FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (script in state.scripts) {
          OutlinedButton(onClick = { actions.runScript(script) }) { Text(script.name) }
        }
        OutlinedButton(onClick = actions.openTerminal) { Text("Terminal") }
      }
      state.problem?.let { Text(it, color = colors.text.error) }
      if (state.scripts.isEmpty() && state.problem == null && !state.scratch) {
        Text("Add a j3.json to the repository to get buttons for setup, dev and test commands.", color = colors.text.info)
      }
    }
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
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      SectionLabel("Thread")
      Fact("Agent", state.agent)
      Fact("Started", state.started)
    }
  }
}
