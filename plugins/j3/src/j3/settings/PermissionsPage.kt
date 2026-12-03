package j3.settings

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.project.Project
import j3.permissions.rules.AllowRead
import j3.permissions.rules.ProjectRules
import j3.permissions.rules.noAllowRulePattern
import j3.ui.J3Palette
import j3.ui.shadeColor
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.jewel.ui.component.Text
import javax.swing.JComponent

/** One rule as the page lists it: the words in front of the pattern (null for an allow rule), the pattern, how often it spoke, and a [note] when j3 no longer honours it. */
data class RuleRow(val words: String?, val pattern: String, val count: String, val note: String? = null)

/** What the page shows of one project: its rules from `j3.json`, j3's allow rules for it, and what is wrong with either file. */
data class PermissionsShown(
  val projectRules: List<RuleRow>, val allowed: List<RuleRow>, val problems: List<String>,
  /** What the page says where a list is empty. */
  val projectEmpty: String, val allowEmpty: String,
)

const val NO_PROJECT_RULES = "This project's j3.json has no never or ask rules."
const val NO_ALLOW_RULES = "No command runs without asking. A command's card offers to keep a rule for it."
const val NO_RULE_KEPT = "j3 no longer keeps a rule for this program."
const val PROJECT_RULES_HEAD = "THIS PROJECT'S RULES · FROM j3.json, READ-ONLY HERE"
const val ALLOW_RULES_HEAD = "ALLOWED WITHOUT ASKING · KEPT BY j3 ON THIS MAC, NEVER IN THE REPOSITORY"

/** Ruling 8, in the board's words. */
const val RULES_WHERE_ASKED = "Rules apply only where the agent asks j3. In Claude's Auto and Bypass modes and Codex's Full access the agent does not ask, so j3 sees nothing. j3 is not a sandbox."

/** `refused 3 times`, `used once`, `not yet asked since j3 started`. The counts are kept in memory since j3 started. */
internal fun timesWord(verb: String, n: Int): String = when (n) {
  0 -> "not yet $verb since j3 started"
  1 -> "$verb once"
  else -> "$verb $n times"
}

/** The page's model of one project: [rules] of its `j3.json`, [allow] of j3's file, and [counts] of each rule since j3 started. */
fun permissionsShown(rules: ProjectRules, allow: AllowRead, counts: Map<String, Int>): PermissionsShown = PermissionsShown(
  projectRules = rules.never.map { RuleRow("Never run", it, timesWord("refused", counts[it] ?: 0)) } +
                 rules.ask.map { RuleRow("Always asked", it, timesWord("asked", counts[it] ?: 0)) },
  allowed = allow.patterns.map { RuleRow(null, it, timesWord("used", counts[it] ?: 0), NO_RULE_KEPT.takeIf { _ -> noAllowRulePattern(it) }) },
  problems = listOfNotNull(rules.problem, allow.problem),
  projectEmpty = NO_PROJECT_RULES, allowEmpty = NO_ALLOW_RULES,
)

/** The projects the page can show, each with the name of its folder. */
fun projectChoices(projects: List<String>): List<Pair<String, String>> = projects.map { it to it.trimEnd('/').substringAfterLast('/').ifEmpty { it } }

/** The project shown first: the one of the thread in front when it is listed, else the first. */
fun pickedProject(projects: List<String>, front: String?): String? = front?.takeIf { it in projects } ?: projects.firstOrNull()

/** What the page reads for one project. Reads files: never on the UI thread. */
internal fun readPermissions(project: String): PermissionsShown =
  permissionsShown(j3.permissions.rules.readProjectRules(project), j3.permissions.rules.AllowRulesStore(j3.permissions.rules.allowRulesFile()).read(project),
                   j3.permissions.rules.ruleCounters.counts(project))

/** A pattern as code, as the board draws it: mono, a thin line round it. */
@Composable
private fun CodeChip(text: String) {
  val shape = RoundedCornerShape(4.dp)
  Text(text, fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = 1,
       modifier = Modifier.background(shadeColor(J3Palette.panel), shape).border(1.dp, shadeColor(J3Palette.line), shape).padding(horizontal = 4.dp))
}

@Composable
private fun RuleRowView(row: RuleRow, remove: (() -> Unit)?) {
  Column {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
          row.words?.let { Text(it) }
          CodeChip(row.pattern)
        }
        Text(row.count, color = shadeColor(J3Palette.dim), fontSize = 12.sp)
        row.note?.let { Text(it, color = shadeColor(J3Palette.warnMark), fontSize = 12.sp) }
      }
      if (remove != null) PageButton("Remove", press = remove)
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(shadeColor(J3Palette.panel)))
  }
}

/** The projects as a row of segments, the picked one filled. */
@Composable
private fun ProjectSegments(choices: List<Pair<String, String>>, picked: String?, pick: (String) -> Unit) {
  val shape = RoundedCornerShape(6.dp)
  Row(Modifier.clip(shape).border(1.dp, shadeColor(J3Palette.strongLine), shape)) {
    choices.forEachIndexed { i, (path, name) ->
      if (i > 0) Box(Modifier.width(1.dp).height(22.dp).background(shadeColor(J3Palette.strongLine)))
      Text(name, maxLines = 1, softWrap = false,
           modifier = Modifier.then(if (path == picked) Modifier.background(shadeColor(J3Palette.selection)) else Modifier)
             .clickable(role = Role.RadioButton) { pick(path) }.padding(horizontal = 10.dp, vertical = 2.dp))
    }
  }
}

/** What the page can do. */
internal class PermissionsPageActions(val pick: (String) -> Unit, val open: (String) -> Unit, val remove: (String, String) -> Unit)

/**
 * Settings › Permissions as the board `Rules` draws it: one frame with the head and `Open j3.json`, the projects,
 * the project's own rules read-only, j3's allow rules with `Remove`, and ruling 8's line at its foot.
 */
@Composable
internal fun PermissionsPageContent(choices: List<Pair<String, String>>, picked: String?, shown: PermissionsShown?, actions: PermissionsPageActions) {
  val frameLine = shadeColor(J3Palette.line)
  val frame = RoundedCornerShape(8.dp)
  val dim = shadeColor(J3Palette.dim)
  Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
    Column(Modifier.fillMaxWidth().clip(frame).border(1.dp, frameLine, frame)) {
      Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Permissions", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        if (picked != null) PageButton("Open j3.json") { actions.open(picked) }
      }
      Box(Modifier.fillMaxWidth().height(1.dp).background(frameLine))
      if (choices.isEmpty()) Text("No project is open in j3.", color = dim, modifier = Modifier.padding(12.dp))
      else Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) { ProjectSegments(choices, picked) { actions.pick(it) } }
      if (shown != null && picked != null) {
        for (problem in shown.problems) Text(problem, color = shadeColor(J3Palette.warnMark), fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        Text(PROJECT_RULES_HEAD, color = dim, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 2.dp))
        if (shown.projectRules.isEmpty()) Text(shown.projectEmpty, color = dim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
        for (row in shown.projectRules) RuleRowView(row, null)
        Text(ALLOW_RULES_HEAD, color = dim, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 2.dp))
        if (shown.allowed.isEmpty()) Text(shown.allowEmpty, color = dim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
        for (row in shown.allowed) RuleRowView(row) { actions.remove(picked, row.pattern) }
      }
      Text(RULES_WHERE_ASKED, color = dim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
    }
    Text("A request to edit j3.json is always asked. An allow list written into j3.json is ignored, and this page says so.", color = dim, fontSize = 12.sp)
  }
}

/** What the page holds: the projects, the one picked, and what was read of it. */
internal data class PermissionsHeld(val choices: List<Pair<String, String>> = emptyList(), val picked: String? = null, val shown: PermissionsShown? = null)

/**
 * The page "Permissions": shows and removes, and stores nothing that waits for Apply. A press of `Remove` writes j3's
 * file at once. The project's rules are read from its `j3.json` and opened as a tab with `Open j3.json`.
 */
internal class J3PermissionsConfigurable(private val project: Project? = null, private val openRules: ((String) -> Unit)? = null) : SearchableConfigurable {
  private val held = MutableStateFlow(PermissionsHeld())

  override fun getId(): String = SettingsPage.PERMISSIONS.id

  override fun getDisplayName(): String = SettingsPage.PERMISSIONS.title

  private fun read(pick: String?) {
    val front = project?.takeIf { !it.isDisposed && j3.workspace.J3Workspace.isWorkspace(it) }?.getServiceIfCreated(j3.ui.ThreadsController::class.java)?.visibleId()
      ?.let { j3.sessions.ThreadSessions.getInstance().store.get(it)?.projectPath }
    val application = com.intellij.openapi.application.ApplicationManager.getApplication()
    application.executeOnPooledThread {
      val projects = j3.projects.J3Projects().list()
      val picked = pick?.takeIf { it in projects } ?: pickedProject(projects, front)
      held.value = PermissionsHeld(projectChoices(projects), picked, picked?.let { readPermissions(it) })
    }
  }

  override fun createComponent(): JComponent {
    read(null)
    org.jetbrains.jewel.foundation.enableNewSwingCompositing()
    val actions = PermissionsPageActions(
      pick = { read(it) },
      open = { path -> openRules?.invoke(path) },
      remove = { path, pattern ->
        com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
          j3.permissions.rules.AllowRulesStore(j3.permissions.rules.allowRulesFile()).remove(path, pattern)
          read(path)
        }
      },
    )
    return j3.ui.j3ComposePanel {
      val now by held.collectAsState()
      PermissionsPageContent(now.choices, now.picked, now.shown, actions)
    }
  }

  override fun isModified(): Boolean = false

  override fun apply() {}
}
