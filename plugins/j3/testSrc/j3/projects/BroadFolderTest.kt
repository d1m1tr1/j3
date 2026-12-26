package j3.projects

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Paths only: nothing here reads the disk. The home folder is a made-up path. */
class BroadFolderTest {
  private val home = "/Users/someone"

  @Test
  fun `the whole disk, the home folder, a folder above it and a volume are broad`() {
    assertEquals(Broad.ROOT, broadFolder("/", home))
    assertEquals(Broad.HOME, broadFolder(home, home))
    assertEquals(Broad.HOME, broadFolder("$home/", home))
    assertEquals(Broad.HOME, broadFolder("$home/work/..", home))
    assertEquals(Broad.ABOVE_HOME, broadFolder("/Users", home))
    assertEquals(Broad.VOLUME, broadFolder("/Volumes", home))
    assertEquals(Broad.VOLUME, broadFolder("/Volumes/Backup", home))
  }

  @Test
  fun `a folder inside home or inside a volume is no broad folder`() {
    assertNull(broadFolder("$home/work", home))
    assertNull(broadFolder("$home/Documents", home))
    assertNull(broadFolder("/Volumes/Backup/work", home))
    assertNull(broadFolder("/Users/other", home))
    assertNull(broadFolder("/opt", home))
  }

  @Test
  fun `a walk passes over Library, the guarded folders and the volumes that it enters from outside`() {
    for (folder in listOf("Library", "Library/Caches", "Desktop", "Documents/x", "Downloads", "Music", "Movies", "Pictures", "Public", "Library/Mobile Documents/com~apple~CloudDocs")) {
      assertTrue(passedOver("$home/$folder", home, home), folder)
    }
    assertTrue(passedOver("/Volumes", "/", home))
    assertTrue(passedOver("/Volumes/Backup", "/", home))
  }

  @Test
  fun `a walk looks into a plain folder, its own top, and a guarded folder that it started in`() {
    assertFalse(passedOver("$home/work", home, home))
    assertFalse(passedOver("$home/Documentsx", home, home))
    assertFalse(passedOver(home, home, home))
    assertFalse(passedOver("$home/Documents/site/src", "$home/Documents/site", home))
    assertFalse(passedOver("$home/Library/Mobile Documents/notes/a", "$home/Library/Mobile Documents/notes", home))
    assertFalse(passedOver("/Volumes/Backup/work/src", "/Volumes/Backup/work", home))
  }

  @Test
  fun `untracked files of a repository at a broad folder are not listed`() {
    assertEquals("--untracked-files=no", untrackedFlag(home, "--untracked-files=all", home))
    assertEquals("--untracked-files=no", untrackedFlag("/", "--untracked-files=normal", home))
    assertEquals("--untracked-files=all", untrackedFlag("$home/work", "--untracked-files=all", home))
  }

  @Test
  fun `the question names the folder with a tilde, says what it is, and lists the limits`() {
    val added = broadQuestion(home, Broad.HOME, home, mac = true)
    assertEquals("~ is not a good project", added.title)
    assertTrue(added.text.startsWith("It is your whole home folder"), added.text)
    assertTrue("macOS can ask" in added.text, added.text)
    assertEquals("If you add it anyway:", added.limitsHead)
    assertEquals(BROAD_LIMITS, added.limits)
    assertEquals("A folder inside it is a better project.", added.footer)
    assertEquals("/ is not a good project", broadQuestion("/", Broad.ROOT, home).title)
    assertTrue(broadQuestion("/", Broad.ROOT, home).text.startsWith("It is the whole disk"))
    assertTrue(broadQuestion("/Users", Broad.ABOVE_HOME, home).text.startsWith("It holds your home folder"))
    assertEquals("/Volumes/Backup is not a good project", broadQuestion("/Volumes/Backup", Broad.VOLUME, home).title)
    assertFalse("macOS" in broadQuestion(home, Broad.HOME, home, mac = false).text)
    val told = broadQuestion(home, Broad.HOME, home, existing = true)
    assertEquals("~ is a project of j3", told.title)
    assertEquals("A folder inside it is a better project. j3 says this once.", told.footer)
  }
}
