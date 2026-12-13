package j3.agents

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Paths only: nothing here reads the disk. The home folder is a made-up path. */
class PathSkipTest {
  private val home = "/Users/someone"

  @Test
  fun `entries on a volume and in a guarded home folder are passed over`() {
    for (entry in listOf("/Volumes/tools/bin", "/Volumes", "$home/Documents/bin", "$home/Desktop", "$home/Downloads/x/bin", "$home/Library/Mobile Documents/com~apple~CloudDocs/bin",
                         "$home/bin/../Documents/bin", "$home/Music/", "$home/Movies", "$home/Pictures", "$home/Public/bin")) {
      assertTrue(skippedPathEntry(entry, home), entry)
    }
  }

  @Test
  fun `the usual entries are looked in`() {
    for (entry in listOf("/usr/bin", "/opt/homebrew/bin", "$home/bin", "$home/.local/bin", "$home/Library/pnpm", "$home/Documentsx/bin", "relative/bin", "")) {
      assertFalse(skippedPathEntry(entry, home), entry)
    }
  }

  @Test
  fun `the skipped entries of a PATH each once, in their order`() {
    assertEquals(listOf("/Volumes/tools/bin", "$home/Documents/bin"), skippedPathEntries("/usr/bin:/Volumes/tools/bin::$home/Documents/bin:/Volumes/tools/bin", home))
    assertEquals(emptyList<String>(), skippedPathEntries(null, home))
  }

  @Test
  fun `the line names the entries with a tilde and says how to name the program`() {
    assertNull(pathSkipLine(emptyList(), home))
    assertEquals(
      "j3 did not look in 2 folders of your PATH: /Volumes/tools/bin, ~/Documents/bin. macOS asks before an app reads them. " +
      "To use a program there, press Locate… on its row, or give its full path in Configure.",
      pathSkipLine(listOf("/Volumes/tools/bin", "$home/Documents/bin"), home),
    )
    assertTrue(pathSkipLine(listOf("/Volumes/x"), home)!!.startsWith("j3 did not look in 1 folder of your PATH: /Volumes/x."))
  }

  @Test
  fun `capitals and small letters do not get past the skip, as the disk of a Mac does not tell them apart`() {
    assertTrue(skippedPathEntry("/volumes/tools/bin", home))
    assertTrue(skippedPathEntry("$home/documents/bin", home))
    assertTrue(skippedPathEntry("/users/someone/Desktop", home))
  }

  @Test
  fun `a home folder on a volume keeps its own entries, but not its guarded folders`() {
    val onVolume = "/Volumes/Users/me"
    assertFalse(skippedPathEntry("$onVolume/.local/bin", onVolume))
    assertFalse(skippedPathEntry("$onVolume/bin", onVolume))
    assertTrue(skippedPathEntry("$onVolume/Documents/bin", onVolume))
    assertTrue(skippedPathEntry("/Volumes/tools/bin", onVolume))
  }
}
