package j3.settings

import j3.palette.PaletteItem
import j3.permissions.PermissionMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SettingsCatalogTest {
  private fun names(query: String, values: SettingsValues = SettingsValues(), limit: Int = 50) = settingItems(values, query, limit).map { it.name }

  @Test
  fun `the entries are the settings that exist, page by page`() = j3.withTempHome {
    assertEquals(
      listOf(
        "Settings › Agents",
        "Settings › Agents › Agent and model", "Settings › Agents › Effort", "Settings › Agents › Mode", "Settings › Agents › Works in", "Settings › Agents › Start in Plan",
        "Settings › Agents › When a limit is reached",
        "Settings › Agents › Selection in a file goes with the next message",
        "Settings › Agents › Keep the computer awake while agents work",
        "Settings › Agents › Remind agents of j3’s tools",
        "Settings › Agents › Download adapters in the background", "Settings › Agents › Suggest the next message", "Settings › Agents › Look for new versions of j3",
        "Settings › Worktrees › Worktree folder", "Settings › Worktrees › Branch prefix",
        "Settings › Worktrees › Remove the worktree of a settled thread when nothing in it would be lost",
        "Settings › Worktrees › Remove the worktree of a deleted thread when nothing in it would be lost",
        "Settings › Quick actions (j3.json)",
        "Settings › Permissions", "Settings › Git and pull requests", "Settings › Git and pull requests › Create pull requests as drafts", "Settings › Git and pull requests › Fetch from remotes in the background", "Settings › Artifacts › Pages from",
        "Settings › Browser › Open links of a thread in",
        "Settings › Notifications › Needs an approval or asks a question", "Settings › Notifications › Finishes", "Settings › Notifications › Fails",
        "Settings › Notifications › Reaches a usage limit", "Settings › Notifications › Play a sound", "Settings › Notifications › Also for the thread in front while j3 is active",
        "Settings › Keymap", "Settings › Appearance", "Settings › Appearance › Motion",
        "Settings › Plugins", "Settings › Plugins › Browse the plugin marketplace",
      ),
      SETTING_ENTRIES.map(::settingName),
    )
    // Every box of the notifications has its entry, under its own words.
    for (choice in NOTIFY_CHOICES) assertTrue(SETTING_ENTRIES.any { it.page == SettingsPage.NOTIFICATIONS && it.label == choice.label }, choice.label)
    // Every page has an entry, and every entry an id of its own.
    assertEquals(SettingsPage.entries.toSet(), SETTING_ENTRIES.map { it.page }.toSet())
    assertEquals(SETTING_ENTRIES.size, SETTING_ENTRIES.map { it.id }.toSet().size)
  }

  @Test
  fun `issue 74 - motion, reduce motion and animation find the setting on Appearance, with what it is set to`() = j3.withTempHome {
    for (query in listOf("motion", "reduce motion", "animation")) {
      val item = settingItems(SettingsValues(), query, 50).first()
      assertEquals("Settings › Appearance › Motion", item.name, query)
      assertEquals(SettingsPage.APPEARANCE.id, item.pageId)
    }
    fun value(setting: j3.ui.kit.MotionSetting) = SETTING_ENTRIES.single { it.id == "appearance.motion" }.value(SettingsValues(motion = setting))
    assertEquals(listOf("System", "On", "Off"), j3.ui.kit.MotionSetting.entries.map(::value))
  }

  @Test
  fun `no setting is called a workspace, a word that names the sets of projects`() {
    for (entry in SETTING_ENTRIES) {
      assertTrue(!settingName(entry).contains("workspace", ignoreCase = true), settingName(entry))
      for (word in entry.words) assertTrue(!word.contains("workspace", ignoreCase = true), word)
    }
    assertTrue(!WORKS_IN.contains("workspace", ignoreCase = true))
  }

  @Test
  fun `an entry says what it is set to, a box as on or off, a page nothing`() = j3.withTempHome { home ->
    fun value(label: String?, page: SettingsPage, values: SettingsValues = SettingsValues()) = SETTING_ENTRIES.single { it.page == page && it.label == label }.value(values)
    // As the pages show the defaults.
    assertEquals("As the last thread", value("Agent and model", SettingsPage.AGENTS))
    assertEquals("The agent's own", value("Effort", SettingsPage.AGENTS))
    // Auto by default (P15D), and the setting is Mode, as the board names it.
    assertEquals("Auto", value("Mode", SettingsPage.AGENTS))
    assertEquals("As the last thread of the project", value("Works in", SettingsPage.AGENTS))
    assertEquals("Pause and ask", value("When a limit is reached", SettingsPage.AGENTS))
    assertEquals("on", value(SELECTION_SETTING, SettingsPage.AGENTS))
    // Start in Plan is a switch: on or off, as a box.
    assertEquals("off", value(START_IN_PLAN_SETTING, SettingsPage.AGENTS))
    assertEquals("on", value(START_IN_PLAN_SETTING, SettingsPage.AGENTS, SettingsValues(defaults = NewThreadDefaults(startInPlan = true))))
    assertEquals("off", value("Play a sound", SettingsPage.NOTIFICATIONS))
    assertEquals("on", value("Finishes", SettingsPage.NOTIFICATIONS))
    assertEquals("off", value(CLEAN_SETTLED_SETTING, SettingsPage.WORKTREES))
    assertEquals(home.resolve("worktrees").toString(), value("Worktree folder", SettingsPage.WORKTREES))
    assertEquals("j3/", value("Branch prefix", SettingsPage.WORKTREES))
    assertEquals("team/", value("Branch prefix", SettingsPage.WORKTREES, SettingsValues(worktrees = WorktreeSettings(branchPrefix = "team/"))))
    for (page in listOf(SettingsPage.AGENTS, SettingsPage.QUICK_ACTIONS, SettingsPage.KEYS, SettingsPage.APPEARANCE, SettingsPage.PLUGINS)) assertEquals("", value(null, page))
    assertEquals("off", value(MARKETPLACE_SWITCH, SettingsPage.PLUGINS))
    assertEquals("on", value(MARKETPLACE_SWITCH, SettingsPage.PLUGINS, SettingsValues(pluginMarketplace = true)))
    // As they are stored.
    val stored = SettingsValues(
      notify = NotifySettings(sound = true, finished = false),
      defaults = NewThreadDefaults(agentId = "replay", modelId = "m-1", effortId = "high", permissionMode = PermissionMode.AUTO, worktree = true, startInPlan = true),
      worktrees = WorktreeSettings(root = "/tmp/elsewhere", cleanSettled = true), selectionWithMessage = false,
    )
    assertEquals("Replay · m-1", value("Agent and model", SettingsPage.AGENTS, stored))
    assertEquals("Replay", value("Agent and model", SettingsPage.AGENTS, stored.copy(defaults = stored.defaults.copy(modelId = null))))
    assertEquals("high", value("Effort", SettingsPage.AGENTS, stored))
    assertEquals("Auto", value("Mode", SettingsPage.AGENTS, stored))
    assertEquals("New worktree", value("Works in", SettingsPage.AGENTS, stored))
    assertEquals("on", value(START_IN_PLAN_SETTING, SettingsPage.AGENTS, stored))
    assertEquals("Resume at reset", value("When a limit is reached", SettingsPage.AGENTS, stored.copy(onLimit = OnLimit.RESUME_AT_RESET)))
    assertEquals("off", value(SELECTION_SETTING, SettingsPage.AGENTS, stored))
    assertEquals("on", value("Play a sound", SettingsPage.NOTIFICATIONS, stored))
    assertEquals("off", value("Finishes", SettingsPage.NOTIFICATIONS, stored))
    assertEquals("on", value(CLEAN_SETTLED_SETTING, SettingsPage.WORKTREES, stored))
    assertEquals("off", value(CLEAN_DELETED_SETTING, SettingsPage.WORKTREES, stored))
    assertEquals("/tmp/elsewhere", value("Worktree folder", SettingsPage.WORKTREES, stored))
    // An agent that is chosen and no longer set up says so, as its page does.
    assertEquals("gone (not set up)", value("Agent and model", SettingsPage.AGENTS, stored.copy(defaults = NewThreadDefaults(agentId = "gone"))))
  }

  @Test
  fun `entries are found by their whole name, ranked as actions are, each with its value and the page it opens`() = j3.withTempHome {
    assertEquals(
      listOf(PaletteItem.SettingItem(SettingsPage.NOTIFICATIONS.id, "notifications.sound", "Settings › Notifications › Play a sound", "off")),
      settingItems(SettingsValues(), "sound", 50),
    )
    assertEquals("on", settingItems(SettingsValues(notify = NotifySettings(sound = true)), "SOUND ", 50).single().value)
    // The page's name is part of the name.
    assertEquals(listOf("Settings › Keymap"), names("keymap"))
    assertEquals(4, names("worktrees ›").size)
    // The name is searched, not what the entry is set to ("The agent's own" finds nothing); the section's name is part of it.
    assertEquals(SETTING_ENTRIES.filter { it.page == SettingsPage.AGENTS }.map(::settingName), names("agent"))
    assertEquals(emptyList<String>(), names("agent's own"))
    // A word that starts with the query before a place inside a word.
    assertEquals(listOf("Settings › Agents › Effort", "Settings › Notifications › Also for the thread in front while j3 is active"), names("ef").take(1) + names("thread in f"))
    // Every name begins with the word Settings: that word finds them all, in their order.
    assertEquals(SETTING_ENTRIES.map(::settingName), names("settings"))
    assertEquals(listOf("Settings › Agents", "Settings › Agents › Agent and model"), names("agent", limit = 2))
    assertEquals(emptyList<String>(), names("no such setting"))
    // Nothing typed: the first ones.
    assertEquals(SETTING_ENTRIES.take(4).map(::settingName), names("", limit = 4))
  }

  @Test
  fun `issue 18 - the switch of j3's own versions is found by its name, by j3 versions and by updates, and opens Agents`() = j3.withTempHome {
    for (query in listOf("new versions of j3", "j3 versions", "updates", "Check for Updates")) {
      val found = settingItems(SettingsValues(), query, 50).firstOrNull { it.settingId == "agents.j3versions" }
      assertEquals(PaletteItem.SettingItem(SettingsPage.AGENTS.id, "agents.j3versions", "Settings › Agents › Look for new versions of j3", "on"), found, query)
    }
    assertEquals("off", settingItems(SettingsValues(j3VersionLook = false), "j3 versions", 50).first { it.settingId == "agents.j3versions" }.value)
  }

  @Test
  fun `issue 18 - the note under the switch is the drawing's`() {
    assertEquals(
      "When you choose Check for Updates, j3 asks api.github.com for the newest release of j3. It sends no account and no id. It never asks by itself.",
      j3VersionsNote("api.github.com"),
    )
    assertEquals("Look for new versions of j3", J3_VERSIONS_SETTING)
  }

  @Test
  fun `the switch that keeps the computer awake is on at first, is found by what it does, and is kept`() = j3.withTempHome {
    for (query in listOf("awake", "sleep", "caffeinate")) {
      val found = settingItems(SettingsValues(), query, 50).firstOrNull { it.settingId == "agents.awake" }
      assertEquals(PaletteItem.SettingItem(SettingsPage.AGENTS.id, "agents.awake", "Settings › Agents › Keep the computer awake while agents work", "on"), found, query)
    }
    val file = j3.J3Paths.home().resolve("settings.json")
    java.nio.file.Files.createDirectories(file.parent)
    J3Settings(file).also { it.load(); it.change { now -> now.copy(keepAwake = false) }; it.save() }
    assertEquals(false, J3Settings(file).also { it.load() }.values.value.keepAwake)
  }

  @Test
  fun `the switch of the words about j3's tools is on at first, is found by what it does, and is kept`() = j3.withTempHome {
    for (query in listOf("remind", "j3's tools", "reminder")) {
      val found = settingItems(SettingsValues(), query, 50).firstOrNull { it.settingId == "agents.remind" }
      assertEquals(PaletteItem.SettingItem(SettingsPage.AGENTS.id, "agents.remind", "Settings › Agents › Remind agents of j3’s tools", "on"), found, query)
    }
    assertEquals(AgentTab.SETUP, agentTabFor("agents.remind"))
    assertEquals(AgentTab.SETUP, agentSearchTab("remind"))
    val file = j3.J3Paths.home().resolve("settings.json")
    java.nio.file.Files.createDirectories(file.parent)
    J3Settings(file).also { it.load(); it.change { now -> now.copy(remindTools = false) }; it.save() }
    assertEquals(false, J3Settings(file).also { it.load() }.values.value.remindTools)
  }

  @Test
  fun `the switch of the adapter is found by what it does, and says whether it is on`() = j3.withTempHome {
    for (query in listOf("adapter", "npm", "node", "download adapters", "background")) {
      val found = settingItems(SettingsValues(), query, 50).firstOrNull { it.settingId == "agents.adapters" }
      assertEquals(PaletteItem.SettingItem(SettingsPage.AGENTS.id, "agents.adapters", "Settings › Agents › Download adapters in the background", "on"), found, query)
    }
    assertEquals("off", settingItems(SettingsValues(adapterFetch = false), "adapter", 50).first { it.settingId == "agents.adapters" }.value)
  }

  @Test
  fun `the switch of the suggested message is found by what it does, is on with no word about it in the file, and says what it costs`() = j3.withTempHome {
    for (query in listOf("suggest", "suggestion", "predict", "next prompt", "next message")) {
      val found = settingItems(SettingsValues(), query, 50).firstOrNull { it.settingId == "agents.suggest" }
      assertEquals(PaletteItem.SettingItem(SettingsPage.AGENTS.id, "agents.suggest", "Settings › Agents › Suggest the next message", "on"), found, query)
    }
    val file = j3.J3Paths.home().resolve("settings.json")
    java.nio.file.Files.createDirectories(file.parent)
    java.nio.file.Files.writeString(file, """{"version":1,"values":{}}""")
    assertEquals(true, J3Settings(file).also { it.load() }.values.value.suggestNextMessage)
    J3Settings(file).also { it.load(); it.change { now -> now.copy(suggestNextMessage = false) }; it.save() }
    assertEquals(false, J3Settings(file).also { it.load() }.values.value.suggestNextMessage)
    val note = settingsPageWord("suggest.note")
    for (word in listOf("Only you send it", "can use some of your plan or credit", "small model of Codex", "OpenCode and the other agents get fixed sentences")) org.junit.jupiter.api.Assertions.assertTrue(word in note, word)
  }

  @Test
  fun `no setting is for one agent alone, and a file with the switch of before is read as any other`() = j3.withTempHome {
    // Settings › Agents has what goes for all of them (#120).
    for (query in listOf("antigravity", "second prompt", "while it works")) assertEquals(emptyList<String>(), settingItems(SettingsValues(), query, 50).filter { "Antigravity" in it.toString() }.map { it.toString() }, query)
    val file = j3.J3Paths.home().resolve("settings.json")
    java.nio.file.Files.createDirectories(file.parent)
    java.nio.file.Files.writeString(file, """{"version":1,"steerAntigravity":false,"keepAwake":false}""")
    val read = J3Settings(file).also { it.load() }
    assertEquals(SettingsValues(keepAwake = false), read.values.value)
    assertEquals(emptyList<java.nio.file.Path>(), java.nio.file.Files.list(file.parent).use { files -> files.filter { it != file }.toList() })
    read.change { it.copy(remindTools = false) }
    read.save()
    assertEquals(false to false, J3Settings(file).also { it.load() }.values.value.let { it.keepAwake to it.remindTools })
  }
}
