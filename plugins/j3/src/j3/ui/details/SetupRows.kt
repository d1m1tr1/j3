package j3.ui.details

import j3.setup.SetupGroup
import j3.setup.SetupRow
import j3.threads.pluginOf

/**
 * The [rows] of the skills with those the thread [used] first ([skillUsed]), as the board of the setup draws them.
 * The rows of each part keep the order they had. So the mark of a used skill is in sight before `Show N more`.
 */
fun usedFirst(rows: List<SetupRow>, used: Set<String>): List<SetupRow> {
  if (used.isEmpty()) return rows
  val (first, rest) = rows.partition { skillUsed(it, used) }
  return first + rest
}

private const val PLUGIN_SOURCE = "Plugin "

/**
 * What a row of [group] says at its right edge, when [source] is where the row is from. A skill of a plugin j3
 * knows says the name of the plugin: `Superpowers`. Every other row says its source as it is: `Plugin codex`, `User`.
 */
fun sourceShown(group: SetupGroup, source: String): String {
  if (group != SetupGroup.SKILLS || !source.startsWith(PLUGIN_SOURCE)) return source
  val plugin = source.removePrefix(PLUGIN_SOURCE).trim()
  // The table of the plugins is asked through a name of a plugin's skill: the role is not used.
  return pluginOf("$plugin:skill")?.takeIf { it.known }?.name ?: source
}

internal fun setupName(group: SetupGroup, name: String, index: Int): String =
  if (group == SetupGroup.PLUGINS && name == j3.setup.UNNAMED) detailsText("setup.hiddenPlugin").format(index + 1) else name

internal fun setupDetail(group: SetupGroup, detail: String): String =
  if (group == SetupGroup.COMMANDS && detail.isBlank()) detailsText("setup.noDescription") else detail
