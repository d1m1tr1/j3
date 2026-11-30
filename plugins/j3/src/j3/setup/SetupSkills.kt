package j3.setup

/** The kinds of agent j3 knows how to name a skill for. */
enum class AgentKind { CLAUDE, CODEX, OTHER }

/** The kind of the agent with this id. */
fun agentKind(agentId: String): AgentKind = when (agentId) {
  "claude" -> AgentKind.CLAUDE
  "codex" -> AgentKind.CODEX
  else -> AgentKind.OTHER
}

/**
 * A skill as the setup scan found it: its [name], what it is for, where it is from (`User`, `Project`,
 * `Plugin superpowers`), and the id of its [plugin] for a skill of a plugin. Names and descriptions only.
 */
data class SetupSkill(val name: String, val description: String, val source: String, val plugin: String? = null)

/** A name that is typed into a message as it is: letters, digits, `.`, `_` and `-`, beginning with a letter or a digit. */
private val PLAIN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
private const val PLUGIN_SOURCE = "Plugin "

/**
 * The skills among [groups], what the setup scan found for a thread. A name is the text of a file: a skill whose
 * name, or whose plugin's name, is no plain name is left out, because the name is typed into a message. A skill
 * that was found twice under one name and source is one.
 */
fun setupSkills(groups: List<SetupGroupView>): List<SetupSkill> = skillsOf(groups.firstOrNull { it.group == SetupGroup.SKILLS }?.rows.orEmpty())

private const val DESCRIPTION_SHOWN = 120

/** The skills among the [rows] of a scan, as [setupSkills] takes them. A description is one plain line, cut, without characters that are not shown. */
fun skillsOf(rows: List<SetupRow>): List<SetupSkill> = rows.mapNotNull { row ->
  val plugin = row.source.takeIf { it.startsWith(PLUGIN_SOURCE) }?.removePrefix(PLUGIN_SOURCE)?.trim()
  if (!PLAIN.matches(row.name) || (plugin != null && !PLAIN.matches(plugin))) null
  else SetupSkill(row.name, j3.ui.chat.plain(j3.ui.chat.plainLine(row.detail), DESCRIPTION_SHOWN, oneLine = true).trim(), row.source, plugin)
}.distinctBy { it.name to it.source }

/**
 * The skills of the agent [agentId] for a thread that works in [folder], as the setup scan finds them: names as
 * they are, not cut for a row. Reads the disk, within the readers' budget: not for the UI thread. A folder that
 * cannot be read gives none, and never fails.
 */
fun readSetupSkills(agentId: String, folder: String): List<SetupSkill> {
  val j3Home = System.getProperty("j3.home")
  val dev = devSetup?.takeIf { !j3Home.isNullOrBlank() }
  val setup = try {
    setupReaderFor(dev?.first ?: agentId)?.read(setupHome(j3Home, System.getProperty("user.home")), dev?.second ?: java.nio.file.Path.of(folder))
  }
  catch (_: Exception) {
    null
  }
  return skillsOf(setup?.groups?.get(SetupGroup.SKILLS).orEmpty())
}

/**
 * [skill] as it is named in a message to an agent of [agent]. Claude takes `/<plugin>:<name>` for a skill of a
 * plugin and `/<name>` for any other. Codex takes `$<name>`. Any other agent gets the name alone.
 */
fun skillMention(agent: AgentKind, skill: SetupSkill): String = when (agent) {
  AgentKind.CLAUDE -> if (skill.plugin != null) "/${skill.plugin}:${skill.name}" else "/${skill.name}"
  AgentKind.CODEX -> "$" + skill.name
  AgentKind.OTHER -> skill.name
}

/** The agent whose setup is read for a thread of [agentId]: in a dev run with fixtures, the agent of the fixtures. */
fun setupAgent(agentId: String): String = devSetup?.takeIf { !System.getProperty("j3.home").isNullOrBlank() }?.first ?: agentId
