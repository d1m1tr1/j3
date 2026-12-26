package j3.settings

import j3.palette.PaletteItem
import j3.permissions.label
import j3.worktrees.worktreesRoot

/**
 * One setting of j3 as the palette lists it: the [page] it is on, an [id] of its own, its [label] as its page writes
 * it (null for an entry that is the page itself) and what it is set to ([value]: `on` or `off` for a box).
 */
data class SettingEntry(
  val page: SettingsPage, val id: String, val label: String?,
  /** What the setting can be set to, in the words of its list: the search over the sections finds a section by them too. */
  val words: List<String> = emptyList(),
  /** Other words the search finds the entry by, after the matches of its name: `updates` for the switch of j3's versions. */
  val also: List<String> = emptyList(),
  val value: (SettingsValues) -> String = { "" },
)

/** The label of the setting that picks the agent and the model of a new thread together. */
const val AGENT_AND_MODEL = "Agent and model"

/**
 * The label of the setting that says where a new thread works: this checkout or a new worktree. Not "Workspace":
 * that word names the sets of projects a window shows.
 */
const val WORKS_IN = "Works in"

/** The head of the choice for a thread whose turn a usage limit ends. */
const val LIMIT_SETTING = "When a limit is reached"

/** The words of the two boxes of the page Worktrees. */
const val CLEAN_SETTLED_SETTING = "Remove the worktree of a settled thread when nothing in it would be lost"
const val CLEAN_DELETED_SETTING = "Remove the worktree of a deleted thread when nothing in it would be lost"

private fun box(on: Boolean): String = if (on) "on" else "off"

/** The settings that exist, in the order of their pages: every one a row of the palette's Actions. A page without settings of j3's own to name is one entry. */
val SETTING_ENTRIES: List<SettingEntry> = listOf(
  SettingEntry(SettingsPage.AGENTS, "agents", null),
  // What a new thread starts with: on the page of the agents, under the names its controls have.
  SettingEntry(SettingsPage.AGENTS, "agents.agent", AGENT_AND_MODEL) { values ->
    // As the page shows the stored choice: the agent's name and the model, and that the agent is no longer set up.
    values.defaults.agentId?.let { id ->
      val name = j3.agents.AgentDefinitions.byId(id)?.name ?: values.customAgents.firstOrNull { it.id == id }?.name
      listOfNotNull(name ?: id, values.defaults.modelId).joinToString(" · ") + if (name == null) " (not set up)" else ""
    } ?: AS_LAST_THREAD
  },
  SettingEntry(SettingsPage.AGENTS, "agents.effort", "Effort") { it.defaults.effortId ?: AGENTS_OWN },
  SettingEntry(SettingsPage.AGENTS, "agents.mode", DEFAULT_MODE_SETTING, words = DEFAULT_MODE_TABS.map { it.label }) { migrated(it.defaults).permissionMode.label },
  SettingEntry(SettingsPage.AGENTS, "agents.worktree", WORKS_IN, words = WORKTREE_CHOICES.map { it.label }) { values -> WORKTREE_CHOICES.first { it.value == values.defaults.worktree }.label },
  SettingEntry(SettingsPage.AGENTS, "agents.start", START_IN_PLAN_SETTING) { box(it.defaults.startInPlan) },
  SettingEntry(SettingsPage.AGENTS, "agents.limit", LIMIT_SETTING, words = OnLimit.entries.map { it.label }) { it.onLimit.label },
  SettingEntry(SettingsPage.AGENTS, "agents.selection", SELECTION_SETTING) { box(it.selectionWithMessage) },
  SettingEntry(SettingsPage.AGENTS, "agents.awake", AWAKE_SETTING, also = listOf("sleep", "caffeinate", "power")) { box(it.keepAwake) },
  SettingEntry(SettingsPage.AGENTS, "agents.remind", REMIND_SETTING, also = listOf("j3's tools", "reminder", "instructions")) { box(it.remindTools) },
  SettingEntry(SettingsPage.AGENTS, "agents.adapters", ADAPTER_SETTING, also = listOf("adapters", "npm", "Node.js", "background download")) { box(it.adapterFetch) },
  SettingEntry(SettingsPage.AGENTS, "agents.suggest", SUGGEST_SETTING, also = listOf("suggestion", "predict", "tab", "next prompt")) { box(it.suggestNextMessage) },
  SettingEntry(SettingsPage.AGENTS, "agents.antigravity", STEER_ANTIGRAVITY_SETTING, also = listOf("steer", "running turn", "second prompt")) { box(it.steerAntigravity) },
  SettingEntry(SettingsPage.AGENTS, "agents.j3versions", J3_VERSIONS_SETTING, also = listOf("j3 versions", "Check for Updates", "updates")) { box(it.j3VersionLook) },
  SettingEntry(SettingsPage.WORKTREES, "worktrees.folder", "Worktree folder") { worktreesRoot(it.worktrees.root).toString() },
  SettingEntry(SettingsPage.WORKTREES, "worktrees.prefix", "Branch prefix") { j3.worktrees.branchPrefixOf(it.worktrees.branchPrefix) },
  SettingEntry(SettingsPage.WORKTREES, "worktrees.settled", CLEAN_SETTLED_SETTING) { box(it.worktrees.cleanSettled) },
  SettingEntry(SettingsPage.WORKTREES, "worktrees.deleted", CLEAN_DELETED_SETTING) { box(it.worktrees.cleanDeleted) },
  SettingEntry(SettingsPage.QUICK_ACTIONS, "actions", null),
  SettingEntry(SettingsPage.PERMISSIONS, "permissions", null),
  SettingEntry(SettingsPage.GIT, "git", null, words = listOf("gh", "GitHub", "pull request")),
  SettingEntry(SettingsPage.GIT, "git.drafts", j3.pulls.DRAFTS_SETTING) { box(it.pullDrafts) },
  SettingEntry(SettingsPage.GIT, "git.fetch", j3.pulls.FETCH_SETTING) { box(it.gitBackgroundFetch) },
  SettingEntry(SettingsPage.ARTIFACTS, "artifacts.hosts", PAGES_FROM, words = listOf("artifact", "page", "host", "claude.ai")),
  SettingEntry(
    SettingsPage.BROWSER, "browser.links", LINK_OPEN_SETTING,
    words = LinkOpen.entries.map { it.label },
    also = listOf("link", "links", "browser", "system browser"),
  ) { it.linkOpen.label },
) + NOTIFY_CHOICES.zip(listOf("approval", "finished", "failed", "limited", "sound", "active")).map { (choice, id) ->
  SettingEntry(SettingsPage.NOTIFICATIONS, "notifications.$id", choice.label) { box(choice.get(it.notify)) }
} + listOf(
  SettingEntry(SettingsPage.KEYS, "keymap", null), SettingEntry(SettingsPage.APPEARANCE, "appearance", null),
  SettingEntry(SettingsPage.APPEARANCE, "appearance.motion", MOTION_SETTING, words = listOf("System", "On", "Off"), also = listOf("reduce motion", "animation")) { values ->
    when (values.motion) {
      j3.ui.kit.MotionSetting.SYSTEM -> settingsPageWord("motion.system")
      j3.ui.kit.MotionSetting.ON -> settingsPageWord("motion.on")
      j3.ui.kit.MotionSetting.OFF -> settingsPageWord("motion.off")
    }
  },
  SettingEntry(SettingsPage.PLUGINS, "plugins", null),
  SettingEntry(SettingsPage.PLUGINS, "plugins.marketplace", MARKETPLACE_SWITCH) { box(it.pluginMarketplace) },
)

/** What an entry is called: `Settings › Notifications › Play a sound`, or `Settings › Keymap` for a page. */
fun settingName(entry: SettingEntry): String = listOfNotNull("Settings", entry.page.title, entry.label).joinToString(" › ")

/**
 * The entries whose whole name holds [query], ranked as actions are (a name that starts with it, then a word that
 * does, then anywhere), [limit] at most, each with what it is set to in [values]. An empty query gives the first ones.
 */
fun settingItems(values: SettingsValues, query: String, limit: Int, browser: Boolean = true): List<PaletteItem.SettingItem> {
  val entries = if (browser) SETTING_ENTRIES else SETTING_ENTRIES.filter { it.page != SettingsPage.BROWSER }
  val wanted = query.trim()
  val found = if (wanted.isEmpty()) entries
              else entries.mapNotNull { entry ->
                val rank = j3.palette.rank(settingName(entry), wanted) ?: entry.also.mapNotNull { j3.palette.rank(it, wanted) }.minOrNull()?.plus(3)
                rank?.let { it to entry }
              }.sortedBy { it.first }.map { it.second }
  return found.take(limit.coerceAtLeast(0)).map { PaletteItem.SettingItem(it.page.id, it.id, settingName(it), it.value(values)) }
}
