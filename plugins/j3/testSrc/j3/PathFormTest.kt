package j3

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The one form of a path in j3 ([pathForm]) and what is asked of it, for Windows and for the other systems. */
class PathFormTest {
  @Test
  fun `a Windows path is held with slashes`() {
    assertEquals("C:/Users/test/work/shop", pathForm("C:\\Users\\test\\work\\shop", windows = true))
    assertEquals("C:/Users/test/work/shop", pathForm("C:/Users\\test/work\\shop", windows = true))
    assertEquals("src/main/a.kt", pathForm("src\\main\\a.kt", windows = true))
  }

  @Test
  fun `the letter of a drive is a capital`() {
    assertEquals("C:/work", pathForm("c:\\work", windows = true))
    assertEquals("C:/", pathForm("c:/", windows = true))
    assertEquals("c/work", pathForm("c/work", windows = true))
  }

  @Test
  fun `the long form of a Windows path is the plain one`() {
    assertEquals("C:/work/shop", pathForm("\\\\?\\c:\\work\\shop", windows = true))
    assertEquals("//server/share/shop", pathForm("\\\\?\\UNC\\server\\share\\shop", windows = true))
  }

  @Test
  fun `a share keeps its two slashes`() {
    assertEquals("//server/share/shop", pathForm("\\\\server\\share\\shop", windows = true))
  }

  @Test
  fun `the form of a form is the same`() {
    for (path in listOf("C:/", "C:/a b/c", "//server/share", "a/b", "", "~/work")) assertEquals(path, pathForm(path, windows = true))
  }

  @Test
  fun `another system keeps every character`() {
    for (path in listOf("/home/me/a\\b", "\\\\server\\share", "c:\\work", "c:/work", "\\\\?\\c:\\work", "/")) assertEquals(path, pathForm(path, windows = false))
  }

  @Test
  fun `a whole path starts at a root of its system`() {
    for (path in listOf("C:/", "C:/work", "c:\\work", "//server/share", "\\\\server\\share")) assertTrue(isWholePath(path, windows = true), path)
    for (path in listOf("C:", "C:work", "/work", "work", "~/work", "", "//")) assertFalse(isWholePath(path, windows = true), path)
    assertTrue(isWholePath("/work", windows = false))
    for (path in listOf("C:/work", "work", "~/work", "")) assertFalse(isWholePath(path, windows = false), path)
  }

  @Test
  fun `the slash at the end goes, but not that of a root`() {
    assertEquals("C:/", noEndSlash("C:/", windows = true))
    assertEquals("C:/work", noEndSlash("C:/work/", windows = true))
    assertEquals("//server/share", noEndSlash("//server/share/", windows = true))
    assertEquals("/", noEndSlash("/", windows = false))
    assertEquals("/", noEndSlash("///", windows = false))
    assertEquals("/work", noEndSlash("/work//", windows = false))
    // A folder may have this name where there are no drives.
    assertEquals("C:", noEndSlash("C:/", windows = false))
  }

  @Test
  fun `a path lies in a folder and in a root`() {
    assertTrue(liesInFolder("C:/work/shop", "C:/"))
    assertTrue(liesInFolder("C:/work/shop", "C:/work"))
    assertTrue(liesInFolder("/work", "/"))
    assertFalse(liesInFolder("C:/workshop", "C:/work"))
    assertFalse(liesInFolder("C:/work", "C:/work"))
    assertFalse(liesInFolder("D:/work", "C:/"))
  }

  @Test
  fun `steps are taken out of a whole path by its text`() {
    assertEquals("C:/work/shop", plainPath("C:\\work\\.\\x\\..\\shop\\", windows = true))
    assertEquals("C:/", plainPath("C:\\..\\..", windows = true))
    assertEquals("//server/share/a", plainPath("\\\\server\\share\\..\\..\\a", windows = true))
    assertEquals("/work/shop", plainPath("/work//./x/../shop/", windows = false))
    assertEquals("/", plainPath("/..", windows = false))
    assertEquals("/a\\b", plainPath("/a\\b/", windows = false))
  }

  @Test
  fun `the user reads a full path as Windows writes it`() {
    assertEquals("C:\\Users\\test\\work\\shop", shownFullPath("C:/Users/test/work/shop", windows = true))
    assertEquals("C:\\", shownFullPath("C:/", windows = true))
    assertEquals("\\\\server\\share", shownFullPath("//server/share", windows = true))
    assertEquals("~\\work\\shop", shownFullPath("~/work/shop", windows = true))
    assertEquals("~", shownFullPath("~", windows = true))
    // A path inside a folder is git's, and stays as git writes it.
    assertEquals("src/main/a.kt", shownFullPath("src/main/a.kt", windows = true))
    for (path in listOf("/work/shop", "~/work", "C:/work", "a\\b")) assertEquals(path, shownFullPath(path, windows = false))
  }
}
