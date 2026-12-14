package j3

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class J3VersionTest {
  private val said = ArrayList<String>()

  private fun shown(read: () -> String?) = releaseVersion(read, platform = { "263.7307" }, say = { said += it })

  @Test
  fun `the version is the text of the file`() {
    assertEquals("0.1.3", shown { "0.1.3\n" })
    assertEquals("10.20", shown { "10.20" })
    assertEquals(emptyList<String>(), said)
  }

  @Test
  fun `a file that holds no version gives the platform's version and one line in the log`() {
    for (read in listOf<() -> String?>({ null }, { throw java.io.IOException("gone") }, { "" }, { "v0.1.3" }, { "0.1.3\n0.1.4" }, { "soon" })) {
      said.clear()
      assertEquals("263.7307", shown(read))
      assertEquals(listOf("j3: j3/version.txt holds no version, so the version of the platform is shown"), said.toList())
    }
  }

  @Test
  fun `the app has the file, with one version in one line`() {
    val text = J3Version::class.java.classLoader.getResourceAsStream(VERSION_FILE)!!.use { it.readAllBytes().decodeToString() }
    assertTrue(Regex("\\d+(\\.\\d+){1,3}\n").matches(text), text)
    assertEquals(text.trim(), J3Version.shown)
  }

  @Test
  fun `issue 18 - j3 knows its own version only from the file, none for no file, a word or the platform's`() {
    assertEquals("0.1.3", ownVersion { "0.1.3\n" })
    for (read in listOf<() -> String?>({ null }, { "abc" }, { "" }, { throw java.io.IOException("gone") }, { "v0.1.3" })) assertEquals(null, ownVersion(read))
  }
}
