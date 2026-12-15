package j3.ui.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A key of a j3 theme file and what it must resolve to: a token's value in that theme, or a number. */
internal data class ThemeKey(val key: String, val token: KitColor? = null, val number: Int? = null, val onlyDark: Boolean = false, val onlyLight: Boolean = false)

/**
 * The keys of the plan's Task 5 table: the platform draws its trees, popups and tool-window buttons from these, so
 * each must resolve, through the theme's parents and their `*` defaults, to the user's token.
 */
internal val THEME_KEYS: List<ThemeKey> = listOf(
  ThemeKey("main-window-bg", KitColor.SurfaceFrame),
  ThemeKey("MainWindow.background", KitColor.SurfaceFrame),
  ThemeKey("layer-0-bg", KitColor.SurfaceIsland, onlyDark = true),
  ThemeKey("tool-window-bg", KitColor.SurfaceIsland),
  ThemeKey("ToolWindow.background", KitColor.SurfaceIsland),
  ThemeKey("Panel.background", KitColor.SurfaceIsland),
  ThemeKey("layer-0-border", KitColor.Border),
  ThemeKey("Borders.color", KitColor.Border),
  ThemeKey("layer-1-bg", KitColor.SurfaceControl, onlyDark = true),
  ThemeKey("control-bg-raised", KitColor.SurfaceControl),
  ThemeKey("toolbar-bg-hovered", KitColor.SurfaceControl),
  ThemeKey("ActionButton.hoverBackground", KitColor.SurfaceControl),
  ThemeKey("layer-1-border", KitColor.BorderStrong),
  ThemeKey("control-border", KitColor.BorderStrong),
  ThemeKey("Popup.borderColor", KitColor.BorderStrong),
  ThemeKey("text-default", KitColor.Ink),
  ThemeKey("*.foreground", KitColor.Ink),
  ThemeKey("text-muted", KitColor.InkMuted),
  ThemeKey("text-secondary", KitColor.InkSubtle),
  ThemeKey("Label.infoForeground", KitColor.InkSubtle),
  ThemeKey("accent-brand-bg", KitColor.Accent),
  ThemeKey("accent-brand-border", KitColor.Accent),
  ThemeKey("*.focusColor", KitColor.Accent),
  ThemeKey("selection-bg-active", KitColor.Selection),
  ThemeKey("List.selectionBackground", KitColor.Selection),
  ThemeKey("toolbar-selected-bg", KitColor.Selection),
  ThemeKey("ToolWindow.Button.selectedBackground", KitColor.Selection),
  ThemeKey("ToolWindow.Button.selectedForeground", KitColor.Ink, onlyLight = true),
  ThemeKey("Island.arc", number = KitRadius.panel * 2),
  ThemeKey("Island.borderWidth", number = FRAME_GAP),
)

class KitThemeKeysTest {
  private fun check(resource: String, dark: Boolean) {
    val chain = ThemeFiles.chain(resource)
    val wrong = THEME_KEYS.filter { (if (dark) !it.onlyLight else !it.onlyDark) }.mapNotNull { key ->
      val want = key.token?.of(dark) ?: key.number!!
      val got = chain.value(key.key)
      if (got == want) null
      else {
        val shown = { value: Int? -> if (value == null) "nothing" else if (key.token != null) "#%06X".format(value) else value.toString() }
        "${key.key} should be ${key.token?.cssName ?: "the number"} ${shown(want)}, resolves to ${shown(got)}. ${chain.origin(key.key)}"
      }
    }
    assertEquals(emptyList<String>(), wrong, wrong.joinToString("\n"))
  }

  @Test
  fun `every key of j3 Dark resolves to the user's dark token`() = check("/themes/j3Dark.theme.json", dark = true)

  @Test
  fun `every key of j3 Light resolves to the user's light token`() = check("/themes/j3Light.theme.json", dark = false)

  @Test
  fun `the button of an open tool window keeps white words in j3 Dark`() {
    assertEquals(0xFFFFFF, ThemeFiles.chain("/themes/j3Dark.theme.json").value("ToolWindow.Button.selectedForeground"))
  }

  @Test
  fun `j3 Light is a light child of Islands Light with the light colours of the editor, and nothing more than the table`() {
    val text = javaClass.getResource("/themes/j3Light.theme.json")!!.readText()
    val file = kotlinx.serialization.json.Json.parseToJsonElement(text).jsonObjectOf()
    assertEquals("\"j3 Light\"", file["name"].toString())
    assertEquals("false", file["dark"].toString())
    assertEquals("\"Islands Light\"", file["parentTheme"].toString())
    assertEquals("\"Light\"", file["editorScheme"].toString())
    val steps = ThemeFiles.chain("/themes/j3Light.theme.json").steps
    assertEquals("/themes/islands/ManyIslandsLight.theme.json", steps[1].resource)
    val tableKeys = THEME_KEYS.map { it.key }.toSet()
    val own = steps[0].colors.keys + steps[0].ui.keys
    assertTrue(tableKeys.containsAll(own), "keys of j3 Light outside the table: ${own - tableKeys}")
  }
}

private fun kotlinx.serialization.json.JsonElement.jsonObjectOf() = this as kotlinx.serialization.json.JsonObject
