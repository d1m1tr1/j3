package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import j3.setup.SetupGroup
import j3.setup.SetupSkill
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip
import org.jetbrains.jewel.ui.component.Text

/** Whether j3 can read the skills of the agent with this id: only then the box names `$ skills`. */
fun hasSkillsReader(agentId: String): Boolean = j3.setup.setupReaderFor(j3.setup.setupAgent(agentId)) != null

/**
 * Whether [skill] is among the skills the thread [used] ([j3.ui.details.usedSkills]). A skill of a plugin is used
 * when the agent named it with that plugin, any other when the agent named it alone.
 */
fun skillIsUsed(skill: SetupSkill, used: Set<String>): Boolean {
  val name = skill.name.lowercase()
  return if (skill.plugin != null) "${skill.plugin.lowercase()}:$name" in used else name in used
}

/**
 * The skills to offer for what was typed after `$`: those whose name starts with [query], then those whose name
 * holds it. In each part the skills [used] in this thread stand first, then the order of the names. A query with a
 * colon is a plugin and a name, as Claude writes a skill of a plugin. Case does not matter.
 */
fun matchSkills(skills: List<SetupSkill>, query: String, used: Set<String>): List<SetupSkill> {
  val typed = query.lowercase()
  val plugin = typed.substringBefore(':', "").takeIf { ':' in typed }
  val wanted = typed.substringAfter(':')
  val among = skills.filter { plugin == null || it.plugin?.lowercase() == plugin }
    .sortedWith(compareBy<SetupSkill> { !skillIsUsed(it, used) }.thenBy { it.name.lowercase() }.thenBy { it.source })
  val starts = among.filter { it.name.lowercase().startsWith(wanted) }
  val holds = among.filter { !it.name.lowercase().startsWith(wanted) && wanted in it.name.lowercase() }
  return starts + holds
}

/** A skill as a row of the menu: its [name], what it is for, where it is from, and whether this thread [used] it. */
data class SkillRow(val name: String, val note: String, val source: String, val used: Boolean)

fun skillRow(skill: SetupSkill, used: Set<String>): SkillRow =
  SkillRow(skill.name, skill.description, j3.ui.details.sourceShown(SetupGroup.SKILLS, skill.source), skillIsUsed(skill, used))

/** The one row of a menu that has no skill for what was typed: the words, and what was typed with its `$`. */
fun noSkill(query: String): Pair<String, String> = "No skill named " to "$" + query

const val SKILLS_HINT = "↑↓ to move · ⏎ or Tab to insert · Esc to close · used in this thread first"

/**
 * Whether the menu of the skills takes a key: with [rows] to pick from, every key of a menu. With none, only Esc
 * ([enter] false): ⏎, Tab and the arrows do in the box what they do without a menu.
 */
fun skillMenuTakes(rows: Int, enter: Boolean): Boolean = rows > 0 || !enter

/** Whether the menu of the skills is drawn: the caret stands in a `$`, Esc did not close it for this very text, and there are skills to offer. */
fun skillMenuShown(trigger: Trigger?, dismissed: Trigger?, offered: Int): Boolean = skillsAsked(trigger, dismissed) && offered > 0

/**
 * Whether the skills are read again: the caret stands in a `$` whose menu was not closed. Also with none to offer
 * yet: a skill that was added since the last reading is found by typing `$`.
 */
fun skillsAsked(trigger: Trigger?, dismissed: Trigger?): Boolean = trigger?.kind == TriggerKind.SKILL && trigger != dismissed

/**
 * The menu `$` opens, as its board draws it: the name in the fixed-width face, with a green dot when the thread
 * used the skill, what the skill is for in one dim line, and where it is from at the right. Under the rows a line
 * of hints. With no row, one dim line that says what was typed. The keys are handled by the text box.
 */
@Composable
fun SkillsMenu(rows: List<SkillRow>, selected: Int, typed: String, onPick: (Int) -> Unit) {
  val shape = RoundedCornerShape(KitRadius.dp.popup)
  val ground = Kit.colors.surfaceIsland
  val line = Kit.colors.border
  val dim = Kit.colors.inkMuted
  val quiet = Kit.colors.inkMuted
  val words = Kit.colors.ink
  if (rows.isEmpty()) {
    val (says, name) = noSkill(typed)
    Text(buildAnnotatedString {
      append(says)
      withStyle(SpanStyle(fontFamily = Kit.type.code.fontFamily, fontSize = Kit.type.code.fontSize, color = words)) { append(name) }
    }, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis,
         modifier = Modifier.fillMaxWidth().background(ground, shape).border(KitSpace.stroke, line, shape).padding(horizontal = S.s4, vertical = S.s2))
    return
  }
  Column(Modifier.fillMaxWidth().background(ground, shape).border(KitSpace.stroke, line, shape).padding(S.s1).semantics { contentDescription = "Skills" }, verticalArrangement = Arrangement.spacedBy(KitSpace.stroke)) {
    // Eight rows at most; the list moves so that the selected row stays among them.
    for (index in menuWindow(selected, rows.size)) {
      val row = rows[index]
      val mark = if (index == selected) Modifier.background(Kit.colors.selection, RoundedCornerShape(KitRadius.dp.card)) else Modifier
      Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(KitRadius.dp.card)).then(mark).clickable { onPick(index) }.padding(horizontal = S.s2, vertical = S.s1),
          horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
        Row(horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalAlignment = Alignment.CenterVertically) {
          Text(row.name, color = words, style = Kit.type.code, maxLines = 1, softWrap = false)
          if (row.used) KitTooltip("Used in this thread") { Box(Modifier.size(S.s1_5).background(Kit.colors.success, CircleShape)) }
        }
        Text(row.note, color = if (index == selected) Kit.colors.inkOnSelectionMuted else dim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(row.source, color = if (index == selected) Kit.colors.inkOnSelectionMuted else quiet, style = Kit.type.secondary, maxLines = 1, softWrap = false)
      }
    }
    Box(Modifier.padding(top = S.s1).fillMaxWidth().height(KitSpace.stroke).background(Kit.colors.border))
    Text(SKILLS_HINT, color = quiet, style = Kit.type.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = S.s2, vertical = S.s1))
  }
}
