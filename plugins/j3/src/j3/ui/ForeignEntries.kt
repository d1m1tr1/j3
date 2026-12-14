package j3.ui

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.wm.StartPagePromoter
import com.intellij.openapi.wm.WelcomeTabFactory

/**
 * The platform's actions that j3 takes out. Each opens a page of JetBrains, a form of theirs or their shop of
 * plugins, or does nothing in j3 because there is no page of j3 to open. Taken out whole, not hidden: they are not
 * in a menu, not found by name and not in the list of keys.
 */
val FOREIGN_ACTIONS: List<String> = listOf(
  // Help: no help pages, no videos, no list of keys, no news, nobody to write to.
  "OnlineDocAction", "Help.JetBrainsTV", "Help.KeymapReference", "WhatsNewAction",
  "TechnicalSupport", "ReportProblem", "SendFeedback",
  // The shop of plugins, and what asks it.
  "ShowPlugins", "CheckSuggestedPlugins", "ResetPluginPermissions", "WelcomeScreen.Plugins",
  // The keeping of settings in an account of JetBrains.
  "SettingsSyncStatusAction", "SettingsSyncOpenSettingsAction", "SettingsSyncSeparator",
  // Licences and accounts of JetBrains.
  "Register", "ManageLicenses", "LicenseServer",
)

/**
 * The platform's actions that stay in name only: the platform's own code asks for them by id and fails without
 * them. j3 puts an action in their place that is never shown and does nothing. "Help" opened the help pages of
 * JetBrains, and the menu of the window for a single file is built with it.
 */
val HIDDEN_ACTIONS: List<String> = listOf("HelpTopics")

/** The platform's actions that j3's own take the place of, by id. */
val J3_REPLACED_ACTIONS: Map<String, () -> com.intellij.openapi.actionSystem.AnAction> = mapOf(j3.update.CHECK_FOR_UPDATE_ID to { j3.update.J3CheckForUpdates() })

/** The class of j3's action of each id of [J3_REPLACED_ACTIONS]. */
val J3_REPLACED_CLASSES: Map<String, String> = mapOf(j3.update.CHECK_FOR_UPDATE_ID to "j3.update.J3CheckForUpdates")

/** Stands where an action of [HIDDEN_ACTIONS] was. */
private class NoAction : com.intellij.openapi.project.DumbAwareAction() {
  override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.BGT

  override fun update(e: com.intellij.openapi.actionSystem.AnActionEvent) {
    e.presentation.isEnabledAndVisible = false
  }

  override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) {}
}

/**
 * The plugins j3 bundles for one reason: navigation in files of Java, Kotlin and Python ([j3.nav.PluginNav]), and
 * what those three need. Every other thing they bring to the window is taken out at the start ([removeLanguageEntries]).
 */
val LANGUAGE_PLUGINS: List<String> = listOf(
  "com.intellij.java", "org.jetbrains.kotlin", "PythonCore",
  "com.intellij.modules.json", "org.jetbrains.plugins.yaml", "org.toml.lang",
  "com.intellij.platform.testRunner", "intellij.java.aetherDependencyResolver.plugin",
)

/**
 * The actions of [LANGUAGE_PLUGINS] that stay. None: j3 follows names with its own ⌘B, ⌥F7 and ⌘F12, which ask the
 * plugins through their PSI and not through their actions. Refactoring, building, analysing, running, the wizards
 * of new projects and modules, the consoles, the tours and the rest do nothing a j3 window asks for.
 */
val KEPT_LANGUAGE_ACTIONS: Set<String> = emptySet()

/** Stands where a group of an action of [LANGUAGE_PLUGINS] was: never shown, with nothing in it. */
private class NoGroup : com.intellij.openapi.actionSystem.DefaultActionGroup(), com.intellij.openapi.project.DumbAware {
  override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.BGT

  override fun update(e: com.intellij.openapi.actionSystem.AnActionEvent) {
    e.presentation.isEnabledAndVisible = false
  }
}

/** What [removeLanguageEntries] took out, per plugin: the ids of its actions and the classes of its strips over editors. For a dev command. */
@Volatile internal var languageEntriesTaken: Map<String, Pair<List<String>, List<String>>> = emptyMap()

/**
 * Takes out what [LANGUAGE_PLUGINS] bring to the window but their languages: every action of theirs but
 * [KEPT_LANGUAGE_ACTIONS] is put in place by one that is never shown and does nothing (code of theirs may still ask
 * for an action by its id), and their strips over an editor (no JDK, no interpreter, Kotlin not set up) are not
 * made. Their tool windows are made unavailable as every window the boards do not draw ([j3.ui.windows.windowRule]).
 * Done at every start, before the window is built.
 */
internal fun removeLanguageEntries() {
  val actions = ActionManager.getInstance()
  val taken = LinkedHashMap<String, Pair<List<String>, List<String>>>()
  for (plugin in LANGUAGE_PLUGINS) {
    val ids = (actions as com.intellij.openapi.actionSystem.ex.ActionManagerEx).getPluginActions(com.intellij.openapi.extensions.PluginId.getId(plugin)).filter { it !in KEPT_LANGUAGE_ACTIONS }.sorted()
    val done = ArrayList<String>()
    for (id in ids) {
      val action = actions.getActionOrStub(id) ?: continue
      if (action is NoAction || action is NoGroup) continue
      val words = runCatching { action.templatePresentation.text }.getOrNull()
      actions.replaceAction(id, if (action is com.intellij.openapi.actionSystem.ActionGroup) NoGroup() else NoAction())
      done += if (words.isNullOrBlank()) id else "$id \"$words\""
    }
    taken[plugin] = done to emptyList()
  }
  // Their pages in Settings (compilers, Kotlin, Python's tools, consoles and debugger, JSON schemas, Maven
  // repositories): about building and running, which j3 does not do. The pages of how their files look stay.
  com.intellij.openapi.options.Configurable.APPLICATION_CONFIGURABLE.point
    .unregisterExtensions({ _, adapter -> adapter.pluginDescriptor.pluginId.idString !in LANGUAGE_PLUGINS }, false)
  // The check that puts "Module JDK is not defined" over a Java file: j3 says that in its bottom bar instead.
  com.intellij.openapi.extensions.ExtensionPointName.create<Any>("com.intellij.projectSdkSetupValidator").point
    .unregisterExtensions({ _, adapter -> adapter.pluginDescriptor.pluginId.idString !in LANGUAGE_PLUGINS }, false)
  languageEntriesTaken = taken.mapValues { (plugin, value) -> value.first to languageEntriesTaken[plugin]?.second.orEmpty() }
}

/**
 * Takes out of the window [project] the strips that [LANGUAGE_PLUGINS] put over an editor (no interpreter, Kotlin
 * not set up) and their pages of a project's settings. They are a project's extensions: done when the window opens,
 * and the strips shown are drawn again.
 */
internal fun removeLanguageStrips(project: com.intellij.openapi.project.Project) {
  // Their pages of a project's settings go too, as their pages of the app's settings ([removeLanguageEntries]).
  com.intellij.openapi.options.Configurable.PROJECT_CONFIGURABLE.getPoint(project)
    .unregisterExtensions({ _, adapter -> adapter.pluginDescriptor.pluginId.idString !in LANGUAGE_PLUGINS }, false)
  val strips = HashMap<String, MutableList<String>>()
  com.intellij.ui.EditorNotificationProvider.EP_NAME.getPoint(project).unregisterExtensions({ name, adapter ->
    val plugin = adapter.pluginDescriptor.pluginId.idString
    if (plugin in LANGUAGE_PLUGINS) {
      strips.getOrPut(plugin) { ArrayList() } += name
      false
    }
    else true
  }, false)
  if (strips.isNotEmpty()) {
    val before = languageEntriesTaken
    languageEntriesTaken = (before.keys + strips.keys).associateWith { plugin -> (before[plugin]?.first.orEmpty()) to (before[plugin]?.second.orEmpty() + strips[plugin].orEmpty()).distinct().sorted() }
  }
  com.intellij.ui.EditorNotifications.getInstance(project).updateAllNotifications()
}

/** The actions of [HOSTING_PLUGINS] that [removeHostingEntries] took out, by id. For a dev command. */
@Volatile internal var hostingActionsTaken: List<String> = emptyList()

/** The actions of [HOSTING_PLUGINS] that are still theirs and are not of [KEPT_HOSTING_ACTIONS]. For a dev command. */
internal fun hostingActionsLeft(): List<String> {
  val actions = ActionManager.getInstance() as com.intellij.openapi.actionSystem.ex.ActionManagerEx
  return HOSTING_PLUGINS.flatMap { plugin -> actions.getPluginActions(com.intellij.openapi.extensions.PluginId.getId(plugin)).toList() }
    .filter { it !in KEPT_HOSTING_ACTIONS }.filter { id -> actions.getActionOrStub(id).let { it != null && it !is NoAction && it !is NoGroup } }.sorted()
}

/**
 * Takes the actions of the GitHub and GitLab plugins out of the window, but the ones that open or copy a link
 * ([KEPT_HOSTING_ACTIONS]): each of the others can ask for an account, and so open the plugins' own sign-in, which
 * j3 does not have (it signs in through `gh`). As [removeLanguageEntries]: an action that is never shown and does
 * nothing stands in its place. Their pages in Settings go too. Done at every start, before the window is built.
 */
internal fun removeHostingEntries() {
  val actions = ActionManager.getInstance()
  val done = ArrayList<String>()
  for (plugin in HOSTING_PLUGINS) {
    for (id in (actions as com.intellij.openapi.actionSystem.ex.ActionManagerEx).getPluginActions(com.intellij.openapi.extensions.PluginId.getId(plugin)).sorted()) {
      if (id in KEPT_HOSTING_ACTIONS) continue
      val action = actions.getActionOrStub(id) ?: continue
      if (action is NoAction || action is NoGroup) continue
      actions.replaceAction(id, if (action is com.intellij.openapi.actionSystem.ActionGroup) NoGroup() else NoAction())
      done += id
    }
  }
  hostingActionsTaken = done
  com.intellij.openapi.options.Configurable.APPLICATION_CONFIGURABLE.point
    .unregisterExtensions({ _, adapter -> adapter.pluginDescriptor.pluginId.idString !in HOSTING_PLUGINS }, false)
}

/** Their pages of a project's settings (accounts) go from the window [project] too. */
internal fun removeHostingPages(project: com.intellij.openapi.project.Project) {
  com.intellij.openapi.options.Configurable.PROJECT_CONFIGURABLE.getPoint(project)
    .unregisterExtensions({ _, adapter -> adapter.pluginDescriptor.pluginId.idString !in HOSTING_PLUGINS }, false)
}

/** The names j3 gives to actions of the platform whose own name carries the name of another product. */
val J3_ACTION_NAMES: Map<String, String> = mapOf(
  "CallSaul" to "Repair j3",
  "RestartIde" to "Restart j3…",
  "DeleteOldAppDirs" to "Delete Leftover j3 Directories…",
  "ExportImportGroup" to "Manage j3 Settings",
)

/** The same for the line that says what an action does. */
val J3_ACTION_DESCRIPTIONS: Map<String, String> = mapOf(
  "IncrementalSearch" to "Start incremental search (searches string as you type)",
)

/** The pages of the window that is shown when no project is open, by class: the shop of plugins and a call to a survey of JetBrains. */
private val FOREIGN_WELCOME_CLASSES = setOf(
  "com.intellij.openapi.wm.impl.welcomeScreen.PluginsTabFactory",
  "com.intellij.openapi.wm.impl.welcomeScreen.TechInsightsLabPromoter",
)

/**
 * Takes the entries of other products out of the app, names the rest for j3 and turns off the checks for updates
 * of the app and of plugins. Done at every start, before the window is built. An action that is not there is left alone: the list also names actions of builds that have them.
 */
internal fun removeForeignEntries() {
  val actions = ActionManager.getInstance()
  for (id in FOREIGN_ACTIONS) if (actions.getAction(id) != null) actions.unregisterAction(id)
  for (id in HIDDEN_ACTIONS) if (actions.getAction(id) != null) actions.replaceAction(id, NoAction())
  // Check for Updates is j3's own (issue #18): the macOS app menu, the Help menu and the welcome window call it by this id.
  for ((id, make) in J3_REPLACED_ACTIONS) if (actions.getAction(id)?.javaClass?.name != J3_REPLACED_CLASSES[id]) {
    if (actions.getAction(id) != null) actions.replaceAction(id, make()) else actions.registerAction(id, make())
  }
  for ((id, name) in J3_ACTION_NAMES) actions.getAction(id)?.templatePresentation?.text = name
  for ((id, description) in J3_ACTION_DESCRIPTIONS) actions.getAction(id)?.templatePresentation?.description = description
  removeLanguageEntries()
  removeHostingEntries()
  // Also the pages and promotions of the welcome window that the language plugins bring: their documentation and tours.
  WelcomeTabFactory.WELCOME_TAB_FACTORY_EP.point.unregisterExtensions({ name, adapter -> name !in FOREIGN_WELCOME_CLASSES && adapter.pluginDescriptor.pluginId.idString !in LANGUAGE_PLUGINS }, false)
  StartPagePromoter.START_PAGE_PROMOTER_EP.point.unregisterExtensions({ name, adapter -> name !in FOREIGN_WELCOME_CLASSES && adapter.pluginDescriptor.pluginId.idString !in LANGUAGE_PLUGINS }, false)
  // j3 has no channel of updates and no shop of plugins: the app does not ask those of JetBrains in the background.
  com.intellij.openapi.updateSettings.impl.UpdateSettings.getInstance().apply {
    isCheckNeeded = false
    isPluginsCheckNeeded = false
  }
}

/**
 * The name of a set of keys as j3 shows it, from the name the platform gives it. The platform calls the older set
 * for the Mac after another product: j3 calls it "macOS Classic", and keeps what the platform writes after the name.
 * Every other name stays.
 */
fun keymapNameShown(platformName: String): String =
  if (j3.foreignNames(platformName).isEmpty()) platformName else "macOS Classic" + platformName.substringAfter("Classic", "")

/** The platform's sets of keys, under the names of [keymapNameShown]. */
internal class J3DefaultKeymap : com.intellij.openapi.keymap.impl.DefaultKeymap() {
  override fun getKeymapPresentableName(keymap: com.intellij.openapi.keymap.impl.KeymapImpl): String = keymapNameShown(super.getKeymapPresentableName(keymap))
}
