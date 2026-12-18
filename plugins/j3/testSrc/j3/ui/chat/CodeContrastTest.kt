package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CodeContrastTest {
  private fun resource(path: String) = javaClass.getResource(path)?.readText()

  /** The colour a scheme file gives the words of the key [name]. */
  private fun foreground(file: String, name: String): Int? =
    Regex("""<option name="$name">\s*<value>\s*<option name="FOREGROUND" value="([0-9A-Fa-f]{6})"""").find(file)?.groupValues?.get(1)?.toInt(16)

  private fun plugin() = javaClass.classLoader.getResources("META-INF/plugin.xml").asSequence().map { it.readText() }.first { "<id>j3</id>" in it }

  /**
   * The grounds code stands on in j3 Dark: the editor's (`#191A1C`, Islands Dark) and a message's (`#1E1F22`, the
   * panel); in the light theme both are white.
   */
  private val darkGrounds = listOf(0x191A1C, j3.ui.kit.KitColor.SurfaceIsland.dark)
  private val lightGrounds = listOf(0xFFFFFF, j3.ui.kit.KitColor.SurfaceIsland.light)

  @Test
  fun `comments in j3 Dark are 4·5 to 1 at least on the editor and in a message`() {
    val file = resource("/colorSchemes/j3IslandsDark.xml")!!
    for (key in listOf("DEFAULT_LINE_COMMENT", "DEFAULT_BLOCK_COMMENT", "DEFAULT_DOC_COMMENT")) {
      val color = foreground(file, key)
      assertNotNull(color, key)
      for (ground in darkGrounds) assertTrue(j3.ui.contrast(color!!, ground) >= j3.ui.TEXT_CONTRAST, "$key on %06X: %.2f".format(ground, j3.ui.contrast(color, ground)))
    }
  }

  @Test
  fun `comments and tags in the light theme are 4·5 to 1 at least on white`() {
    val file = resource("/colorSchemes/j3Light.xml")
    assertNotNull(file, "the light scheme's file is missing")
    for (key in listOf("DEFAULT_LINE_COMMENT", "DEFAULT_BLOCK_COMMENT", "DEFAULT_DOC_COMMENT", "DEFAULT_METADATA")) {
      val color = foreground(file!!, key)
      assertNotNull(color, key)
      for (ground in lightGrounds) assertTrue(j3.ui.contrast(color!!, ground) >= j3.ui.TEXT_CONTRAST, "$key on %06X: %.2f".format(ground, j3.ui.contrast(color, ground)))
    }
  }

  @Test
  fun `a comment keeps the italic the scheme gives it`() {
    val light = resource("/colorSchemes/j3Light.xml")!!
    for (key in listOf("DEFAULT_LINE_COMMENT", "DEFAULT_BLOCK_COMMENT", "DEFAULT_DOC_COMMENT")) {
      assertTrue(Regex("""<option name="$key">\s*<value>[^<]*<option name="FOREGROUND"[^>]*>\s*<option name="FONT_TYPE" value="2"""").containsMatchIn(light), key)
    }
    assertTrue(Regex("""<option name="DEFAULT_DOC_COMMENT">\s*<value>[^<]*<option name="FOREGROUND"[^>]*>\s*<option name="FONT_TYPE" value="2"""")
                 .containsMatchIn(resource("/colorSchemes/j3IslandsDark.xml")!!))
  }

  @Test
  fun `the light colours are added to the scheme of the light theme j3 offers`() {
    assertTrue("""<additionalTextAttributes scheme="Light" file="colorSchemes/j3Light.xml"/>""" in plugin())
  }
}
