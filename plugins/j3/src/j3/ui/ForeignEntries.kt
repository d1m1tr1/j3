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

/** Stands where an action of [HIDDEN_ACTIONS] was. */
private class NoAction : com.intellij.openapi.project.DumbAwareAction() {
  override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.BGT

  override fun update(e: com.intellij.openapi.actionSystem.AnActionEvent) {
    e.presentation.isEnabledAndVisible = false
  }

  override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) {}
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
  for ((id, name) in J3_ACTION_NAMES) actions.getAction(id)?.templatePresentation?.text = name
  for ((id, description) in J3_ACTION_DESCRIPTIONS) actions.getAction(id)?.templatePresentation?.description = description
  WelcomeTabFactory.WELCOME_TAB_FACTORY_EP.point.unregisterExtensions({ name, _ -> name !in FOREIGN_WELCOME_CLASSES }, false)
  StartPagePromoter.START_PAGE_PROMOTER_EP.point.unregisterExtensions({ name, _ -> name !in FOREIGN_WELCOME_CLASSES }, false)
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
