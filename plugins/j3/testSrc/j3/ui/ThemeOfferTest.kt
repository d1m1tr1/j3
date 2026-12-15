package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ThemeOfferTest {
  private val installed = listOf(
    "Darcula", "IntelliJ", "JetBrainsLightTheme", "ExperimentalLight", "ExperimentalLightWithLightHeader", "ExperimentalDark",
    "JetBrainsHighContrastTheme", "Islands Dark", "Islands Light", "Islands Darcula", "j3 Dark", "j3 Light",
  )

  @Test
  fun `the list offers j3's dark and light themes, the dark one and the one of high contrast, in this order`() {
    val offer = offeredThemes(installed, current = "j3 Dark")
    assertEquals(listOf("j3 Dark", "j3 Light", "ExperimentalDark", "JetBrainsHighContrastTheme"), offer.offered)
    assertEquals(null, offer.kept)
  }

  @Test
  fun `a user on a theme that is not offered keeps it, as an entry of their own list`() {
    for (theirs in listOf("Darcula", "JetBrainsLightTheme", "IntelliJ", "Islands Dark", "ExperimentalLightWithLightHeader")) {
      val offer = offeredThemes(installed, current = theirs)
      assertEquals(listOf("j3 Dark", "j3 Light", "ExperimentalDark", "JetBrainsHighContrastTheme"), offer.offered)
      assertEquals(theirs, offer.kept)
    }
  }

  @Test
  fun `a user on a light theme j3 offered before is moved to j3 Light once`() {
    // The light theme with the light header was j3's Light; the one with the dark header was before it.
    assertEquals("j3 Light", j3LightTheme("ExperimentalLightWithLightHeader", moved = false, darkHeaderKept = false))
    assertEquals("j3 Light", j3LightTheme("ExperimentalLight", moved = false, darkHeaderKept = false))
    // Once: a user who moved and went back keeps it.
    assertEquals(null, j3LightTheme("ExperimentalLightWithLightHeader", moved = true, darkHeaderKept = false))
    assertEquals(null, j3LightTheme("ExperimentalLight", moved = true, darkHeaderKept = true))
    // A user who was moved to the light header before and went back to the dark one chose it: never moved twice.
    assertEquals(null, j3LightTheme("ExperimentalLight", moved = false, darkHeaderKept = true))
    assertEquals("j3 Light", j3LightTheme("ExperimentalLightWithLightHeader", moved = false, darkHeaderKept = true))
    for (other in listOf("j3 Dark", "j3 Light", "ExperimentalDark", "Islands Light", null)) {
      assertEquals(null, j3LightTheme(other, moved = false, darkHeaderKept = false))
    }
  }

  @Test
  fun `a theme that is not installed is not offered, and a theme that is on and not installed is not kept`() {
    assertEquals(listOf("j3 Dark", "ExperimentalDark"), offeredThemes(listOf("j3 Dark", "ExperimentalDark", "Darcula"), current = null).offered)
    assertEquals(null, offeredThemes(listOf("j3 Dark"), current = "Gone").kept)
  }
}

class SchemeOfferTest {
  private val schemes = listOf("Islands Dark", "Light", "Dark", "High contrast", "Darcula", "Darcula Contrast", "IntelliJ Light", "My colours")

  @Test
  fun `the colours of the editor are offered without the ones named after another product`() {
    assertEquals(listOf("Islands Dark", "Light", "Dark", "High contrast", "My colours"), offeredSchemes(schemes, current = "Islands Dark"))
  }

  @Test
  fun `a user on colours that are not offered keeps them in their own list`() {
    assertEquals(listOf("Islands Dark", "Light", "Dark", "High contrast", "Darcula", "My colours"), offeredSchemes(schemes, current = "Darcula"))
    assertEquals(listOf("Islands Dark", "Light", "Dark", "High contrast", "IntelliJ Light", "My colours"), offeredSchemes(schemes, current = "IntelliJ Light"))
  }

  @Test
  fun `colours the user made or imported stay whatever their name, also before they are the colours that are on`() {
    val withOwn = schemes + listOf("Darcula copy", "IntelliJ Light imported")
    assertEquals(
      listOf("Islands Dark", "Light", "Dark", "High contrast", "My colours", "Darcula copy", "IntelliJ Light imported"),
      offeredSchemes(withOwn, current = "Islands Dark", own = setOf("My colours", "Darcula copy", "IntelliJ Light imported")),
    )
    // Colours of the platform under such a name are still left out.
    assertEquals(listOf("Islands Dark", "Light", "Dark", "High contrast", "My colours"), offeredSchemes(withOwn, current = "Islands Dark", own = setOf("My colours")))
  }
}
