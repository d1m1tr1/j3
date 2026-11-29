package j3.ui.panel

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import j3.setup.SetupFile
import j3.setup.SetupGroupView
import j3.ui.SectionLabel
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import java.nio.file.Path

/**
 * "Agent setup": what the thread's agent brings with it, by kind, each with its count. Read-only. A kind with more
 * than five rows starts closed and opens with a click on its name; a row with a file opens that file as a tab.
 * A row whose file may not be opened any more says `moved` and is a link no longer.
 */
@Composable
fun AgentSetupSection(threadId: String, groups: List<SetupGroupView>, onOpen: (SetupFile, () -> Unit) -> Unit) {
  if (groups.isEmpty()) return
  val colors = JewelTheme.globalColors
  // What the user opened or closed, for this thread.
  var toggled by remember(threadId) { mutableStateOf<Map<j3.setup.SetupGroup, Boolean>>(emptyMap()) }
  // The files that were not where their rows said, until the setup is read again.
  var moved by remember(threadId, groups) { mutableStateOf<Set<Path>>(emptySet()) }
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    SectionLabel("Agent setup")
    for (group in groups) {
      val closed = toggled[group.group] ?: group.collapsed
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
          Modifier.fillMaxWidth().clickable { toggled = toggled + (group.group to !closed) },
          horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(if (closed) "▸" else "▾", color = colors.text.info)
          Text(group.title)
          Text(group.count.toString(), color = colors.text.info)
        }
        if (!closed) {
          for (row in group.rows) {
            val gone = row.file != null && row.file in moved
            val file = row.file?.takeIf { !gone }
            val open = if (file != null) Modifier.clickable { onOpen(SetupFile(group.group, file, group.roots)) { moved = moved + file } } else Modifier
            Row(Modifier.fillMaxWidth().then(open).padding(start = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
              Text(row.name, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (file != null) j3.ui.shadeColor(j3.ui.J3Palette.link) else colors.text.normal)
              Text(listOf(if (gone) "moved" else row.detail, row.source).filter { it.isNotEmpty() }.joinToString(" · "), color = colors.text.info, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
          }
          group.note?.let { Text(it, color = colors.text.info, modifier = Modifier.padding(start = 18.dp)) }
        }
      }
    }
  }
}
