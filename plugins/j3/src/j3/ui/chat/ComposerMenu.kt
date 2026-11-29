package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import j3.agents.AgentCommand
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

/** One row of a composer menu: what is picked, and a quieter note beside it. */
data class MenuRow(
  val title: String, val note: String,
  /** What the row stands under in the menu: the plugin of a plugin's command. Empty for a row that stands under nothing. */
  val group: String = "",
)

/**
 * A command as a menu row: `/compact` and `Agent · what it does`. A command of a plugin (`/superpowers:brainstorm`)
 * stands under its plugin, which says whose it is.
 */
fun commandRow(command: AgentCommand): MenuRow {
  val does = command.description.lineSequence().first()
  val plugin = j3.threads.pluginOf(command.name.removePrefix("/")) ?: return MenuRow(commandText(command), "Agent · $does")
  return MenuRow(commandText(command), does, group = plugin.name)
}

/**
 * [commands] with those of one plugin together: the agent's own first, then each plugin's in the order the plugins
 * first come. Within each the order stays.
 */
fun byPlugin(commands: List<AgentCommand>): List<AgentCommand> {
  val groups = LinkedHashMap<String, MutableList<AgentCommand>>()
  groups[""] = ArrayList()
  for (command in commands) groups.getOrPut(j3.threads.pluginOf(command.name.removePrefix("/"))?.id.orEmpty()) { ArrayList() } += command
  return groups.values.flatten()
}

/**
 * The head drawn over row [index] of [rows], when [first] is the first row that is drawn: the row's plugin, over the
 * first of its rows and over the first row on show. Null for a row that needs none.
 */
fun menuHead(rows: List<MenuRow>, index: Int, first: Int): String? {
  val group = rows.getOrNull(index)?.group?.takeIf { it.isNotEmpty() } ?: return null
  return group.takeIf { index == first || rows.getOrNull(index - 1)?.group != group }
}

/** The list a `/` or `@` opens, drawn inside the composer box above the text. The keys are handled by the text box. */
@Composable
fun ComposerMenu(rows: List<MenuRow>, selected: Int, onPick: (Int) -> Unit, noteAtEnd: Boolean = false, status: String? = null) {
  val colors = JewelTheme.globalColors
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
    // What the menu is still waiting for, when it has nothing to offer yet.
    if (status != null) Text(status, color = colors.text.info, modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp))
    // Eight rows at most; the list moves so that the selected row stays among them.
    val window = menuWindow(selected, rows.size)
    for (index in window) {
      val row = rows[index]
      menuHead(rows, index, window.first)?.let { head ->
        Text(head, color = colors.text.info, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp, top = 4.dp))
      }
      val mark = if (index == selected) Modifier.background(colors.outlines.focused.copy(alpha = 0.22f), RoundedCornerShape(6.dp)) else Modifier
      Row(
        Modifier.fillMaxWidth().then(mark).clickable { onPick(index) }.padding(horizontal = 8.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(row.title, fontWeight = FontWeight.Medium, maxLines = 1)
        Text(row.note, color = colors.text.info, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
             textAlign = if (noteAtEnd) TextAlign.End else TextAlign.Start)
      }
    }
  }
}
