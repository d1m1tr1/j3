package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DiffGroundsTest {
  private fun resource(path: String) = javaClass.getResource(path)?.readText()

  /** The ground a scheme file gives the key [name]. */
  private fun ground(file: String, name: String): String? =
    Regex("""<option name="$name">\s*<value>\s*<option name="BACKGROUND" value="([0-9A-Fa-f]{6})"""").find(file)?.groupValues?.get(1)?.uppercase()

  @Test
  fun `in the dark scheme a removed line has the red ground of the board and an added one the green`() {
    val file = resource("/colorSchemes/j3IslandsDark.xml")
    assertNotNull(file, "the scheme file is missing")
    assertEquals("402A2C", ground(file!!, DIFF_REMOVED_KEY))
    assertEquals("253A2B", ground(file, DIFF_ADDED_KEY))
    // The running app is checked against these two: the dev command `diff-tab` fails the run when the scheme resolves others.
    assertEquals(ground(file, DIFF_REMOVED_KEY) to ground(file, DIFF_ADDED_KEY), DIFF_REMOVED_GROUND to DIFF_ADDED_GROUND)
  }

  @Test
  fun `the keys are the ones the diff viewer draws a deleted and an inserted line with`() {
    assertEquals("DIFF_DELETED", DIFF_REMOVED_KEY)
    assertEquals("DIFF_INSERTED", DIFF_ADDED_KEY)
  }

  @Test
  fun `the grounds are added to the scheme the j3 theme uses`() {
    // j3's own plugin.xml, among those of every plugin the tests run with.
    val plugin = javaClass.classLoader.getResources("META-INF/plugin.xml").asSequence().map { it.readText() }.first { "<id>j3</id>" in it }
    assertTrue("""<additionalTextAttributes scheme="Islands Dark" file="colorSchemes/j3IslandsDark.xml"/>""" in plugin)
    assertTrue(""""editorScheme": "Islands Dark"""" in resource("/themes/j3Dark.theme.json")!!)
  }

  @Test
  fun `who cannot tell red from green keeps the grounds the scheme had for them`() {
    val file = resource("/colorSchemes/j3IslandsDark.xml")!!
    fun option(key: String, name: String) = Regex("""<option name="$key">.*?<option name="$name"([^/]*)/>""", RegexOption.DOT_MATCHES_ALL).find(file)?.groupValues?.get(1).orEmpty()
    for (sight in listOf("deuteranopia", "protanopia")) {
      assertTrue("""$sight="484A4A"""" in option(DIFF_REMOVED_KEY, "BACKGROUND"), sight)
      assertTrue("""$sight="656E76"""" in option(DIFF_REMOVED_KEY, "ERROR_STRIPE_COLOR"), sight)
      assertTrue("""$sight="29452E"""" in option(DIFF_ADDED_KEY, "BACKGROUND"), sight)
      assertTrue("""$sight="468058"""" in option(DIFF_ADDED_KEY, "ERROR_STRIPE_COLOR"), sight)
    }
  }
}
