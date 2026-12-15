package j3.dev

import com.intellij.ide.ui.LafManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import j3.J3Paths
import j3.ui.kit.GALLERY_MAX_H
import j3.ui.kit.GALLERY_ROW_BASES
import j3.ui.kit.GALLERY_W
import j3.ui.kit.HIGH_CONTRAST_THEME
import j3.ui.kit.KIT_THEME_KEYS
import j3.ui.kit.KitGalleryPage
import j3.ui.kit.KitGalleryRowsPage
import j3.ui.kit.KitValues
import j3.ui.kit.LocalKit
import j3.ui.kit.ProvideKit
import j3.ui.kit.kitInks
import j3.ui.kit.kitRgb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import javax.imageio.ImageIO

private val GALLERY_LOG = com.intellij.openapi.diagnostic.Logger.getInstance("j3.dev.KitGallery")

/** The `*` keys of the theme table, asked in the running app under a key of their own. */
private val APP_KEY_OF = mapOf("*.foreground" to "Label.foreground", "*.focusColor" to "Component.focusColor")

/**
 * The colour or number the running app has for [key], as `0xRRGGBB` or a whole number; null when it has none. A name
 * of the theme's `colors` (`main-window-bg`) is not a key of the app: null.
 */
private fun appValue(key: String): Int? {
  val name = APP_KEY_OF[key] ?: key
  if (!name.contains('.')) return null
  val value = javax.swing.UIManager.get(name)
  return when (value) {
    is java.awt.Color -> value.rgb and 0xFFFFFF
    is Number -> value.toInt()
    is String -> value.toIntOrNull()
    else -> com.intellij.ui.JBColor.namedColorOrNull(name)?.rgb?.and(0xFFFFFF)
  }
}

/** The theme keys the running app resolves, against their tokens, in the theme that is on ([dark] or light). */
private fun keyLines(theme: String, dark: Boolean): List<String> = KIT_THEME_KEYS.filter { if (dark) !it.onlyLight else !it.onlyDark }.map { key ->
  val want = key.token?.of(dark) ?: key.number!!
  val got = appValue(key.key)
  fun shown(value: Int?) = when {
    value == null -> "not a key of the app"
    key.token != null -> "#%06X".format(value)
    else -> value.toString()
  }
  // A name of the theme's `colors` is no key of the app; any other key the app does not have is a failure.
  val themeOnly = !key.key.contains('.')
  val verdict = when {
    got == null && themeOnly -> "theme-only"
    got == null -> "MISSING"
    got == want -> "ok"
    else -> "MISMATCH"
  }
  "$theme $verdict ${key.key}${APP_KEY_OF[key.key]?.let { " ($it)" } ?: ""}: wants ${shown(want)}, app has ${shown(got)}"
}

/**
 * `kit-gallery`: the kit's frames 1 and 2 drawn by the kit in j3 Light, j3 Dark and High Contrast, 720 wide as one
 * half of Kit.png (`dev-kit-<light|dark|hc>.png`), and its rows, field, menu and tabs at 15 and 18
 * (`dev-kit-rows-<15|18>.png`). It logs the theme keys the running app resolves against their tokens, and the
 * contrast of every ink of the kit. No thread, no agent. The theme is put back.
 */
internal suspend fun kitGallery(@Suppress("UNUSED_PARAMETER") project: Project): String {
  val laf = LafManager.getInstance()
  val before = withContext(Dispatchers.EDT) { laf.currentUIThemeLookAndFeel }
  val said = ArrayList<String>()
  var mismatches = 0
  var lowInks = 0
  try {
    for ((theme, name) in listOf(j3.ui.J3_LIGHT to "light", j3.ui.J3_DARK to "dark", HIGH_CONTRAST_THEME to "hc")) {
      val found = withContext(Dispatchers.EDT) {
        laf.installedThemes.firstOrNull { it.id == theme }?.let { laf.setCurrentLookAndFeel(it, false); laf.updateUI(); true } ?: false
      }
      if (!found) {
        said += "$name: theme $theme not installed"
        continue
      }
      delay(3500)
      withContext(Dispatchers.EDT) {
        var kit: KitValues? = null
        val page = StatesSheet.compose(GALLERY_W, maxHeight = GALLERY_MAX_H) {
          kit = LocalKit.current
          KitGalleryPage(name)
        }
        ImageIO.write(page, "png", J3Paths.home().resolve("dev-kit-$name.png").toFile())
        val dark = com.intellij.ui.JBColor.isBright().not()
        if (name != "hc") {
          val lines = keyLines(name, dark)
          mismatches += lines.count { "MISMATCH" in it || "MISSING" in it }
          lines.forEach { GALLERY_LOG.info("j3 dev kit-keys $it") }
        }
        kit?.let { values ->
          val (low, lines) = StatesSheet.contrastLines(name, dark, kitInks(values.mode, values.colors))
          lowInks += low
          lines.forEach { GALLERY_LOG.info("j3 dev kit-contrast $it") }
          said += "$name: ${page.width}x${page.height} mode=${values.mode} accent=#%06X".format(values.colors.accent.kitRgb())
        }
        if (name == "dark") {
          for (base in GALLERY_ROW_BASES) {
            val rows = StatesSheet.compose(GALLERY_W, maxHeight = GALLERY_MAX_H) { ProvideKit(base = base) { KitGalleryRowsPage(base) } }
            ImageIO.write(rows, "png", J3Paths.home().resolve("dev-kit-rows-$base.png").toFile())
            said += "rows-$base: ${rows.width}x${rows.height}"
          }
        }
      }
    }
  }
  finally {
    withContext(NonCancellable + Dispatchers.EDT) { if (before != null) { laf.setCurrentLookAndFeel(before, false); laf.updateUI() } }
  }
  return "kit-keys mismatches=$mismatches kit-contrast low=$lowInks " + said.joinToString("; ")
}
