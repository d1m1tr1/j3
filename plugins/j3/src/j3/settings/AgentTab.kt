package j3.settings

internal enum class AgentTab(val title: String) {
  SETUP(settingsPageWord("agents.setup")),
  DEFAULTS(NEW_THREADS_HEAD),
  ACCESS(settingsPageWord("agents.access")),
  UPDATES(settingsPageWord("agents.updates")),
}

/** Opens Settings › Agents at the agents that are not installed ([showJ3Settings]). */
internal const val AGENTS_TO_INSTALL: String = "agents.others"

internal fun agentTabFor(id: String): AgentTab = when (id) {
  "agents", AGENTS_TO_INSTALL -> AgentTab.SETUP
  "agents.awake", "agents.remind" -> AgentTab.SETUP
  "agents.j3versions", "agents.suggest", "agents.adapters" -> AgentTab.UPDATES
  else -> AgentTab.DEFAULTS
}

internal fun agentSearchWords(entries: List<SettingEntry>): List<Pair<AgentTab, String>> = buildList {
  for (tab in AgentTab.entries) add(tab to tab.title)
  add(AgentTab.SETUP to SettingsPage.AGENTS.title)
  add(AgentTab.ACCESS to j3.talk.TALK_SETTING)
  add(AgentTab.ACCESS to j3.talk.START_SETTING)
  add(AgentTab.UPDATES to LOOK_SETTING)
  for (entry in entries) {
    if (entry.page != SettingsPage.AGENTS) continue
    for (word in listOfNotNull(entry.label) + entry.words + entry.also) add(agentTabFor(entry.id) to word)
  }
}

internal fun agentSearchTab(query: String): AgentTab? {
  val term = query.trim()
  if (term.isEmpty()) return null
  val matches = agentSearchWords(SETTING_ENTRIES).filter { it.second.contains(term, ignoreCase = true) }
  return (matches.firstOrNull { it.second.equals(term, ignoreCase = true) } ?: matches.firstOrNull())?.first
}
