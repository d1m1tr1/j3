package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ThemeOfferTest {
  private val installed = listOf(
    "Darcula", "IntelliJ", "JetBrainsLightTheme", "ExperimentalLight", "ExperimentalLightWithLightHeader", "ExperimentalDark",
    "JetBrainsHighContrastTheme", "Islands Dark", "Islands Light", "Islands Darcula", "j3 Dark",
  )

  @Test
  fun `the list offers j3's theme, the light one, the dark one and the one of high contrast, in this order`() {
    val offer = offeredThemes(installed, current = "j3 Dark")
    assertEquals(listOf("j3 Dark", "ExperimentalLight", "ExperimentalDark", "JetBrainsHighContrastTheme"), offer.offered)
    assertEquals(null, offer.kept)
  }

  @Test
  fun `a user on a theme that is not offered keeps it, as an entry of their own list`() {
    for (theirs in listOf("Darcula", "JetBrainsLightTheme", "IntelliJ", "Islands Dark")) {
      val offer = offeredThemes(installed, current = theirs)
      assertEquals(listOf("j3 Dark", "ExperimentalLight", "ExperimentalDark", "JetBrainsHighContrastTheme"), offer.offered)
      assertEquals(theirs, offer.kept)
    }
  }

  @Test
  fun `a theme that is not installed is not offered, and a theme that is on and not installed is not kept`() {
    assertEquals(listOf("j3 Dark", "ExperimentalDark"), offeredThemes(listOf("j3 Dark", "ExperimentalDark", "Darcula"), current = null).offered)
    assertEquals(null, offeredThemes(listOf("j3 Dark"), current = "Gone").kept)
  }
}
