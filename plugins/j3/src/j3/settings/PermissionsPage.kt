package j3.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.project.Project
import j3.permissions.rules.AllowRead
import j3.permissions.rules.ProjectRules
import j3.permissions.rules.noAllowRulePattern
import j3.ui.kit.Kit
import j3.ui.kit.KitMenu
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.MenuItem
import j3.ui.kit.MenuTrigger
import j3.ui.kit.SEGMENTED_MAX
import j3.ui.kit.Segmented
import j3.ui.kit.SettingsCard
import j3.ui.kit.SettingsDivider
import javax.swing.JComponent
import kotlinx.coroutines.flow.MutableStateFlow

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
const val NO_RULE_KEPT = "j3 no longer uses this rule: it lets too much go."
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RuleRowView(row: RuleRow, remove: (() -> Unit)?) {
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val compact = maxWidth < (Kit.size.controlH * 16).dp
    val note = Kit.type.secondary.copy(color = Kit.colors.inkMuted)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s3), verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(S.s1)) {
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalArrangement = Arrangement.spacedBy(S.s1),
          itemVerticalAlignment = Alignment.CenterVertically,
        ) {
          row.words?.let { BasicText(it, style = Kit.type.body.copy(color = Kit.colors.ink)) }
          val shape = RoundedCornerShape(KitRadius.dp.control)
          BasicText(
            row.pattern,
            Modifier.background(Kit.colors.surfaceSunken, shape).border(KitSpace.stroke, Kit.colors.border, shape)
              .padding(horizontal = S.s1),
            style = Kit.type.code.copy(color = Kit.colors.ink),
          )
        }
        if (compact) BasicText(row.count, style = note)
        row.note?.let { BasicText(it, style = note.copy(color = Kit.colors.warning)) }
      }
      if (!compact) BasicText(row.count, style = note)
      if (remove != null) PageButton(settingsPageWord("page.remove"), press = remove)
    }
  }
}

/** Show one project as text. Use a menu when the project names do not fit on a single line. */
@Composable
private fun ProjectSegments(choices: List<Pair<String, String>>, picked: String?, pick: (String) -> Unit) {
  val names = choices.map { it.second }
  val chosen = choices.indexOfFirst { it.first == picked }.coerceAtLeast(0)
  val measurer = rememberTextMeasurer()
  val style = Kit.type.body
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val fits = names.size <= SEGMENTED_MAX && with(LocalDensity.current) {
      val padding = S.s3.roundToPx() * 2
      val width = names.sumOf { measurer.measure(it, style, maxLines = 1).size.width + padding }
      width + KitSpace.stroke.roundToPx() * (names.size + 1) <= constraints.maxWidth
    }
    when {
      names.size == 1 -> BasicText(names.first(), style = style.copy(color = Kit.colors.ink))
      fits -> Segmented(names, chosen, { pick(choices[it].first) })
      else -> {
        var open by remember { mutableStateOf(false) }
        val trigger = remember { FocusRequester() }
        MenuTrigger(names[chosen], open, { open = true }, Modifier.focusRequester(trigger))
        if (open) {
          val close: () -> Unit = {
            open = false
            trigger.requestFocus()
          }
          val top = with(LocalDensity.current) { Kit.size.controlH.dp.roundToPx() }
          Popup(offset = IntOffset(0, top), onDismissRequest = close, properties = PopupProperties(focusable = true)) {
            val items = choices.map { (path, name) -> MenuItem(name, run = { pick(path) }) }
            KitMenu(listOf(items), onClose = close, modifier = Modifier.verticalScroll(rememberScrollState()))
          }
        }
      }
    }
  }
}

/** What the page can do. */
internal class PermissionsPageActions(val pick: (String) -> Unit, val open: (String) -> Unit, val remove: (String, String) -> Unit)

@Composable
internal fun PermissionsPageContent(
  choices: List<Pair<String, String>>, picked: String?, shown: PermissionsShown?, actions: PermissionsPageActions,
) {
  val note = Kit.type.secondary.copy(color = Kit.colors.inkMuted)
  Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(S.s4)) {
    SettingsCard {
      val projects: @Composable () -> Unit = {
        if (choices.isEmpty()) BasicText(settingsPageWord("permissions.empty"), style = note)
        else ProjectSegments(choices, picked, actions.pick)
      }
      val open: @Composable () -> Unit = {
        if (picked != null) PageButton(settingsPageWord("permissions.open")) { actions.open(picked) }
      }
      BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < (Kit.size.controlH * 12).dp) {
          Column(verticalArrangement = Arrangement.spacedBy(S.s2)) {
            projects()
            open()
          }
        }
        else {
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { projects() }
            open()
          }
        }
      }
      if (shown != null && picked != null) {
        for (problem in shown.problems) {
          BasicText(problem, Modifier.padding(top = S.s2), style = note.copy(color = Kit.colors.warning))
        }
        SettingsDivider()
        Column(verticalArrangement = Arrangement.spacedBy(S.s3)) {
          BasicText(PROJECT_RULES_HEAD, style = note)
          if (shown.projectRules.isEmpty()) BasicText(shown.projectEmpty, style = note)
          for (row in shown.projectRules) RuleRowView(row, null)
        }
        SettingsDivider()
        Column(verticalArrangement = Arrangement.spacedBy(S.s3)) {
          BasicText(ALLOW_RULES_HEAD, style = note)
          if (shown.allowed.isEmpty()) BasicText(shown.allowEmpty, style = note)
          for (row in shown.allowed) RuleRowView(row) { actions.remove(picked, row.pattern) }
        }
      }
      SettingsDivider()
      BasicText(RULES_WHERE_ASKED, style = note)
    }
    BasicText(settingsPageWord("permissions.note"), style = note)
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
