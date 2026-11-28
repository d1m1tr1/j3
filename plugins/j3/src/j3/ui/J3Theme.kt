package j3.ui

import com.intellij.ide.ui.LafManager
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.diagnostic.Logger

/** The id and the name of j3's own dark theme: the platform's islands dark theme with the colours of the boards. */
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
  Logger.getInstance("j3.ui.J3Theme").info("j3 theme: was=$current applied=${theme?.id} now=${manager.currentUIThemeLookAndFeel?.id}")
}
