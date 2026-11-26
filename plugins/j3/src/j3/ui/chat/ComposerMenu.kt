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
import j3.agents.AgentCommand
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

/** One row of a composer menu: what is picked, and a quieter note beside it. */
data class MenuRow(val title: String, val note: String)

/** A command as a menu row: `/compact` and `Agent · what it does`. */
fun commandRow(command: AgentCommand): MenuRow = MenuRow(commandText(command), "Agent · " + command.description.lineSequence().first())

/** The list a `/` or `@` opens, drawn inside the composer box above the text. The keys are handled by the text box. */
@Composable
fun ComposerMenu(rows: List<MenuRow>, selected: Int, onPick: (Int) -> Unit, noteAtEnd: Boolean = false, status: String? = null) {
  val colors = JewelTheme.globalColors
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
    // What the menu is still waiting for, when it has nothing to offer yet.
    if (status != null) Text(status, color = colors.text.info, modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp))
    // Eight rows at most; the list moves so that the selected row stays among them.
    for (index in menuWindow(selected, rows.size)) {
      val row = rows[index]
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
