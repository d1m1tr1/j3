package j3.ui

import com.intellij.ide.ui.LafManager
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.diagnostic.Logger

/** The id and the name of j3's own dark theme: the platform's islands dark theme with the user's dark colours. */
const val J3_DARK = "j3 Dark"

/** The platform's theme of a dark start, which a fresh j3 is on before it gets its own. */
private const val PLATFORM_DARK = "Islands Dark"

private const val APPLIED_KEY = "j3.theme.applied"

/**
 * The theme j3 puts on at a start, or null to leave the theme as it is. [current] is the id of the theme that is on.
 * A j3 that is still on the platform's default gets [J3_DARK], once: [applied] says that this was decided before.
 * A user who chose a theme ([userChose]) keeps it.
 */
fun themeToApply(current: String?, userChose: Boolean, applied: Boolean): String? =
  if (applied || userChose || current == J3_DARK) null else J3_DARK

/**
 * Whether the theme [current] is the user's choice. The platform does not keep whether a theme was chosen: a theme
 * other than [platformDefault], and one that follows the system's light and dark ([followsSystem]), was.
 */
fun userChoseTheme(current: String?, platformDefault: String, followsSystem: Boolean): Boolean =
  followsSystem || (current != null && current != platformDefault && current != J3_DARK)

/** Whether the question of the theme is settled: no theme was [wanted], or the wanted one is the theme that is on [now]. */
fun themeDecided(wanted: String?, now: String?): Boolean = wanted == null || wanted == now

/** Puts [J3_DARK] on when [themeToApply] says so. Done at the start of the app, before its window is built. On the UI thread only. */
internal fun applyJ3Theme() {
  val manager = LafManager.getInstance()
  val properties = PropertiesComponent.getInstance()
  val current = manager.currentUIThemeLookAndFeel?.id
  val wanted = themeToApply(current, userChoseTheme(current, PLATFORM_DARK, manager.autodetect), properties.getBoolean(APPLIED_KEY))
  val theme = wanted?.let { id -> manager.installedThemes.firstOrNull { it.id == id } }
  if (theme != null) {
    manager.setCurrentLookAndFeel(theme, false)
    manager.updateUI()
  }
  // Decided once, whatever was decided: a user who goes back to the platform's theme later keeps it. A change that
  // the platform did not make is tried again at the next start: it reports a failed change and leaves the old theme on.
  if (themeDecided(wanted, manager.currentUIThemeLookAndFeel?.id)) properties.setValue(APPLIED_KEY, true)
  val moved = properties.getBoolean(J3_LIGHT_KEY)
  val darkHeaderKept = properties.getBoolean(LIGHT_HEADER_KEY)
  // A theme that follows the system puts its light theme back on at the next change of the system: that one moves
  // too, also while the system is dark.
  val preferLighter = j3LightTheme(manager.preferredLightThemeId, moved, darkHeaderKept)
  preferLighter?.let { id -> manager.installedThemes.firstOrNull { it.id == id } }?.let { manager.setPreferredLightLaf(it) }
  val lighter = j3LightTheme(manager.currentUIThemeLookAndFeel?.id, moved, darkHeaderKept)
  val light = lighter?.let { id -> manager.installedThemes.firstOrNull { it.id == id } }
  if (light != null) {
    manager.setCurrentLookAndFeel(light, false)
    manager.updateUI()
  }
  if (themeDecided(lighter, manager.currentUIThemeLookAndFeel?.id) && themeDecided(preferLighter, manager.preferredLightThemeId)) {
    properties.setValue(J3_LIGHT_KEY, true)
  }
  Logger.getInstance("j3.ui.J3Theme").info("j3 theme: was=$current applied=${(light ?: theme)?.id} now=${manager.currentUIThemeLookAndFeel?.id}")
}

/** The ids of the themes j3 offers, in the order of the list: j3 Dark, j3 Light, Dark, High Contrast. */
private val OFFERED_THEMES = listOf(J3_DARK, J3_LIGHT, "ExperimentalDark", "JetBrainsHighContrastTheme")

/** The light theme j3 offered first: its header is dark, and the items of the header are drawn for a light one. */
private const val LIGHT_DARK_HEADER = "ExperimentalLight"

/** The platform's light theme with a light header, which j3 offered as its Light before j3 Light. */
private const val LIGHT_LIGHT_HEADER = "ExperimentalLightWithLightHeader"

/** The id and the name of j3's own light theme: the platform's islands light theme with the user's light colours. */
const val J3_LIGHT = "j3 Light"

/** Set when j3 decided, once, whether to move users of [LIGHT_DARK_HEADER] to [LIGHT_LIGHT_HEADER]: the move before j3 Light. */
private const val LIGHT_HEADER_KEY = "j3.theme.lightHeader"

/** Set when the move to [J3_LIGHT] was decided. */
private const val J3_LIGHT_KEY = "j3.theme.j3Light"

/**
 * The theme a user on a light theme j3 offered before is moved to: [J3_LIGHT], once ([moved] says it was decided
 * before). A user on [LIGHT_LIGHT_HEADER] is moved; one on [LIGHT_DARK_HEADER] too, unless the earlier move to the
 * light header was already decided ([darkHeaderKept]): such a user is on the dark header by their own choice, or may
 * be, and is not moved a second time. A user who picks one of the old themes again afterwards keeps it.
 */
fun j3LightTheme(current: String?, moved: Boolean, darkHeaderKept: Boolean): String? = when {
  moved -> null
  current == LIGHT_LIGHT_HEADER -> J3_LIGHT
  current == LIGHT_DARK_HEADER && !darkHeaderKept -> J3_LIGHT
  else -> null
}

/** What the list of themes shows: the themes j3 [offered], and the theme the user is on when it is none of those ([kept]). */
data class ThemeOffer(val offered: List<String>, val kept: String?)

/**
 * The themes of the list, by id, out of the [installed] ones. The platform's other themes carry the names of other
 * products and are not offered. A user who is on one of them ([current]) keeps it, and sees it in their own list
 * until they pick another: nobody's theme is changed for them.
 */
fun offeredThemes(installed: List<String>, current: String?): ThemeOffer {
  val offered = OFFERED_THEMES.filter { it in installed }
  return ThemeOffer(offered, current?.takeIf { it in installed && it !in offered })
}

/**
 * The list of themes of the Appearance page and of the quick switch: [offeredThemes] in place of all the platform has.
 * The theme that is kept for its user is the one that was on when the list was first asked for, until the app is
 * started again: the platform builds the list of the Appearance page once, and every list says the same.
 */
internal class J3ThemeListProvider : com.intellij.ide.ui.ThemeListProvider {
  private val onAtFirst: String? by lazy { LafManager.getInstance().currentUIThemeLookAndFeel?.id }

  override fun getShownThemes(): com.intellij.openapi.editor.colors.Groups<com.intellij.ide.ui.laf.UIThemeLookAndFeelInfo> {
    val installed = LafManager.getInstance().installedThemes.toList()
    val offer = offeredThemes(installed.map { it.id }, onAtFirst)
    fun themes(ids: List<String>) = ids.mapNotNull { id -> installed.firstOrNull { it.id == id } }
    return com.intellij.openapi.editor.colors.Groups.create(listOf(themes(offer.offered), themes(listOfNotNull(offer.kept))).filter { it.isNotEmpty() })
  }
}

/**
 * The colours of the editor that j3 offers, by name, out of [names] and in their order. Of the platform's own, the
 * ones named after another product are not offered: Darcula and its kin, and what carries one of the four names. A
 * user who is on one of them ([current]) keeps it in their own list. Colours the user made or imported ([own]) always
 * stay, whatever their name: also the ones just made, which are not the colours that are on yet.
 */
fun offeredSchemes(names: List<String>, current: String?, own: Set<String> = emptySet()): List<String> =
  names.filter { it == current || it in own || (j3.foreignNames(it).isEmpty() && !it.contains("Darcula", ignoreCase = true)) }

/** The colours of the editor in the lists of the Appearance page and of the quick switch: the platform's order, and [offeredSchemes] of it. */
internal class J3EditorSchemesSorter : com.intellij.openapi.editor.colors.EditorColorSchemesSorter {
  private val platform = com.intellij.openapi.editor.colors.impl.EditorColorSchemesSorterImpl()

  /**
   * Whether [scheme] is the user's own: not one the platform or a theme brought, which cannot be changed, and not
   * the user's changed copy of one, which goes by its name.
   */
  private fun isOwn(scheme: com.intellij.openapi.editor.colors.EditorColorsScheme): Boolean {
    val base = com.intellij.openapi.options.Scheme.getBaseName(scheme.name)
    // Colours that were just made or imported are not known to the manager yet: they are the user's.
    val original = com.intellij.openapi.editor.colors.EditorColorsManager.getInstance().getScheme(base) ?: return true
    return !original.isReadOnly
  }

  override fun getOrderedSchemes(schemesMap: Map<String, com.intellij.openapi.editor.colors.EditorColorsScheme>): com.intellij.openapi.editor.colors.Groups<com.intellij.openapi.editor.colors.EditorColorsScheme> {
    val groups = platform.getOrderedSchemes(schemesMap)
    val current = com.intellij.openapi.editor.colors.EditorColorsManager.getInstance().globalScheme.displayName
    val own = groups.items.filter { isOwn(it) }.map { it.displayName }.toSet()
    val offered = offeredSchemes(groups.items.map { it.displayName }, current, own).toSet()
    return com.intellij.openapi.editor.colors.Groups(
      groups.infos.map { com.intellij.openapi.editor.colors.Groups.GroupInfo(it.items.filter { scheme -> scheme.displayName in offered }, it.title) }.filter { it.items.isNotEmpty() })
  }
}
