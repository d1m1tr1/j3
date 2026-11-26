package j3.ui.panel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import j3.actions.ProjectScript
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text

class ThreadPanelActions(
  val openTerminal: () -> Unit = {},
  val runScript: (ProjectScript) -> Unit = {},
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
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text("Run", color = colors.text.info)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = actions.openTerminal) { Text("Open terminal") }
        for (script in state.scripts) {
          OutlinedButton(onClick = { actions.runScript(script) }) { Text(script.name) }
        }
      }
      state.problem?.let { Text(it, color = colors.text.error) }
      if (state.scripts.isEmpty() && state.problem == null) {
        Text("Add a j3.json to the repository to get buttons for setup, dev and test commands.", color = colors.text.info)
      }
    }
  }
}
