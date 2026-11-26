package j3.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intellij.openapi.diagnostic.Logger
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Text

data class ThreadRow(val threadId: String, val title: String, val subtitle: String, val state: String)

data class ThreadGroup(val title: String, val rows: List<ThreadRow>)

data class ThreadsPanelState(val groups: List<ThreadGroup>)

private val LOG = Logger.getInstance("j3.ui.ThreadsPanel")

@Composable
fun ThreadsPanel(state: ThreadsPanelState, onNewThread: () -> Unit = {}) {
  LaunchedEffect(Unit) { LOG.info("j3 threads panel composed") }
  Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    if (state.groups.isEmpty()) {
      Text("No threads yet")
    }
    DefaultButton(onClick = onNewThread) { Text("New thread") }
  }
}
