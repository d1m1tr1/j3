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
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.ui.unit.sp
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.TextField
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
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

/** A small upper-case label over a group of rows or a section, with something short at its right. */
@Composable
fun SectionLabel(text: String, trailing: String = "", modifier: Modifier = Modifier) {
  val dim = JewelTheme.globalColors.text.info
  Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(text.uppercase(), color = dim, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
    if (trailing.isNotEmpty()) Text(trailing, color = dim, fontSize = 11.sp)
  }
}

@Composable
fun ThreadsPanel(state: ThreadsPanelState, actions: ThreadsPanelActions = ThreadsPanelActions(), bar: SettleBar? = null) {
  LaunchedEffect(Unit) { LOG.info("j3 threads panel composed") }
  val dim = JewelTheme.globalColors.text.info
  val query = rememberTextFieldState()
  val shown = state.search(query.text.toString())
  Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      TextField(state = query, placeholder = { Text("Search threads", color = dim) }, modifier = Modifier.weight(1f))
      DefaultButton(onClick = actions.newThread) { Text("New") }
    }
    if (state.groups.isEmpty()) {
      Text("No threads yet. Start one with New.", color = dim)
    }
    else if (shown.groups.isEmpty()) {
      Text("No thread matches.", color = dim)
    }
    var collapsed by remember { mutableStateOf(setOf("Settled")) }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      for (group in shown.groups) {
        // While searching, everything found is shown: a match hidden in a closed group would look like no match.
        val isCollapsed = group.title in collapsed && query.text.isBlank()
        item(key = "group:${group.title}") {
          SectionLabel(
            group.title, "${group.rows.size}" + if (isCollapsed) " ▸" else "",
            Modifier.clickable { collapsed = if (group.title in collapsed) collapsed - group.title else collapsed + group.title }
              .padding(start = 6.dp, end = 6.dp, top = 12.dp, bottom = 2.dp),
          )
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
  val shape = RoundedCornerShape(6.dp)
  // The thread in front is the one row with a filled background; its actions sit on it, so the list stays quiet.
  val background = if (row.selected) Modifier.background(JewelTheme.globalColors.outlines.focused.copy(alpha = 0.22f), shape) else Modifier
  Column(
    Modifier.fillMaxWidth().then(background).clickable { actions.open(row.threadId) }.padding(horizontal = 8.dp, vertical = 6.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      // An unread result is the one thing in the list that asks to be looked at, so its title stands out.
      Text(
        row.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        fontWeight = if (row.status == ThreadStatus.DONE_UNREAD || row.selected) FontWeight.Medium else null,
      )
      if (row.status != ThreadStatus.IDLE && row.status != ThreadStatus.SETTLED) Text(row.statusLabel, color = statusColor(row.status))
      else if (row.time.isNotEmpty()) Text(row.time, color = dim)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(row.subtitle, color = dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      if (row.live) Text(row.time, color = dim, fontSize = 12.sp)
      if (row.selected || row.status == ThreadStatus.SETTLED) {
        if (row.status == ThreadStatus.SETTLED) Text("Reopen", color = dim, fontSize = 12.sp, modifier = Modifier.clickable { actions.settle(row.threadId, false) })
        else if (!row.live) Text("Settle", color = dim, fontSize = 12.sp, modifier = Modifier.clickable { actions.settle(row.threadId, true) })
        Text("Delete", color = dim, fontSize = 12.sp, modifier = Modifier.clickable { actions.delete(row.threadId) })
      }
    }
  }
}
