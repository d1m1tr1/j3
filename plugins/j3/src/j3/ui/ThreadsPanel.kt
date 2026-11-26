package j3.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.intellij.openapi.diagnostic.Logger
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

private val LOG = Logger.getInstance("j3.ui.ThreadsPanel")

/** What the thread list can ask for. */
class ThreadsPanelActions(
  val newThread: () -> Unit = {},
  val open: (threadId: String) -> Unit = {},
  val settle: (threadId: String, settled: Boolean) -> Unit = { _, _ -> },
  val delete: (threadId: String) -> Unit = {},
  val undoSettle: (threadId: String) -> Unit = {},
)

@Composable
fun ThreadsPanel(state: ThreadsPanelState, actions: ThreadsPanelActions = ThreadsPanelActions(), bar: SettleBar? = null) {
  LaunchedEffect(Unit) { LOG.info("j3 threads panel composed") }
  val dim = JewelTheme.globalColors.text.info
  Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    // Starting a thread is the "+" in this panel's title bar. Only an empty list says so in words.
    if (state.groups.isEmpty()) {
      Text("No threads yet", color = dim)
      Text("Start one", color = JewelTheme.globalColors.outlines.focused, modifier = Modifier.clickable(onClick = actions.newThread))
      return@Column
    }
    var collapsed by remember { mutableStateOf(setOf("Settled")) }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      for (group in state.groups) {
        val isCollapsed = group.title in collapsed
        item(key = "group:${group.title}") {
          Row(
            Modifier.fillMaxWidth().clickable { collapsed = if (isCollapsed) collapsed - group.title else collapsed + group.title }
              .padding(top = 8.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(if (isCollapsed) "▸ " else "▾ ", color = dim)
            Text(group.title, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(group.rows.size.toString(), color = dim)
          }
        }
        if (!isCollapsed) {
          items(group.rows, key = { "${group.title}:${it.threadId}" }) { row -> ThreadRowView(row, actions) }
        }
      }
    }
    if (state.summary.isNotEmpty()) {
      // Where to look next: leads to the first thread that is waiting for an answer.
      Text(
        state.summary, color = if (state.needsYouId != null) statusColor(ThreadStatus.APPROVAL) else dim,
        modifier = Modifier.clickable(enabled = state.needsYouId != null) { state.needsYouId?.let(actions.open) },
      )
    }
    if (bar != null) {
      Row(
        Modifier.fillMaxWidth().background(JewelTheme.globalColors.borders.normal, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(bar.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (bar.canUndo) Text("Undo", color = JewelTheme.globalColors.outlines.focused, modifier = Modifier.clickable { actions.undoSettle(bar.threadId) })
      }
    }
  }
}

@Composable
private fun ThreadRowView(row: ThreadRow, actions: ThreadsPanelActions) {
  val dim = JewelTheme.globalColors.text.info
  Column(Modifier.fillMaxWidth().clickable { actions.open(row.threadId) }.padding(horizontal = 6.dp, vertical = 4.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      // An unread result is the one thing in the list that asks to be looked at, so its title stands out.
      Text(
        row.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        fontWeight = if (row.status == ThreadStatus.DONE_UNREAD) FontWeight.Bold else null,
      )
      if (row.status != ThreadStatus.IDLE && row.status != ThreadStatus.SETTLED) Text(row.statusLabel, color = statusColor(row.status))
      else if (row.time.isNotEmpty()) Text(row.time, color = dim)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(row.subtitle, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      if (row.live) {
        Text(row.time, color = dim)
      }
      else if (row.status == ThreadStatus.SETTLED) {
        Text("Reopen", color = dim, modifier = Modifier.clickable { actions.settle(row.threadId, false) })
      }
      else {
        Text("Settle", color = dim, modifier = Modifier.clickable { actions.settle(row.threadId, true) })
      }
      Spacer(Modifier.padding(horizontal = 4.dp))
      Text("Delete", color = dim, modifier = Modifier.clickable { actions.delete(row.threadId) })
    }
  }
}
