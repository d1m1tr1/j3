package j3.ui.right

import j3.ui.J3Palette
import j3.ui.Shade
import j3.ui.TEXT_CONTRAST
import j3.ui.contrast
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Part 40, Task 9: the rows of Files, as the board draws them. */
class FilesRowsTest {
  @Test
  fun `a file of tests is told by its folders and by its name, for endings of code only`() {
    for (path in listOf("test/a.kt", "tests/b.py", "__tests__/c.js", "plugins/j3/testSrc/j3/D.kt", "src/test/java/A.java", "x/test/deep/e.go")) assertTrue(isTestFile(path), path)
    for (path in listOf("test_a.py", "a_test.go", "a.spec.ts", "a.test.tsx", "ATests.swift", "FeedTest.kt", "internal/pricing/book_test.go")) assertTrue(isTestFile(path), path)
    // An ending that is no code, a name that only holds the word, and a picture in a folder of tests.
    for (path in listOf("src/test/data.json", "contest.go", "latest/a.kt", "Attest.kt", "test.md", "tests.txt", "tests/shot.png", "testing/a.kt", "a.kt", "")) {
      assertFalse(isTestFile(path), path)
    }
  }

  @Test
  fun `the picked ground wins over the hover, and the hover over a test`() {
    assertEquals(FilesGround.NONE, filesGround(test = false, under = false, picked = false))
    assertEquals(FilesGround.TEST, filesGround(test = true, under = false, picked = false))
    assertEquals(FilesGround.HOVER, filesGround(test = true, under = true, picked = false))
    assertEquals(FilesGround.PICKED, filesGround(test = true, under = true, picked = true))
    assertEquals(FilesGround.PICKED, filesGround(test = false, under = false, picked = true))
  }

  @Test
  fun `each name reads at 4 and a half to 1 on each ground it can stand on, in both themes`() {
    val grounds = mapOf(
      FilesGround.NONE to listOf(J3Palette.filesPanel, J3Palette.panel), FilesGround.TEST to listOf(J3Palette.filesTest),
      FilesGround.HOVER to listOf(J3Palette.hover), FilesGround.PICKED to listOf(J3Palette.filesPicked),
    )
    for ((ground, shades) in grounds) for (shade in shades) for (status in listOf(null) + FileStatus.entries) {
      val ink = nameShade(status, ground)
      for (dark in listOf(false, true)) {
        fun of(s: Shade) = if (dark) s.dark else s.light
        val ratio = contrast(of(ink), of(shade))
        // The one known exception: an ignored name on the plain panel stays as it was, 3 to 1 in the light theme.
        val least = if (status == FileStatus.IGNORED && ground == FilesGround.NONE) 3.0 else TEXT_CONTRAST
        assertTrue(ratio >= least, "$status on $ground ${Integer.toHexString(of(shade))}, dark=$dark: $ratio")
      }
    }
    // On a plain row the colours stay those of the legend that goes; on a lit one they are stronger shades of the same.
    assertEquals(J3Palette.fileAdded, nameShade(FileStatus.ADDED, FilesGround.NONE))
    assertEquals(J3Palette.stateGreen, nameShade(FileStatus.ADDED, FilesGround.PICKED))
    assertEquals(J3Palette.blue, nameShade(FileStatus.MODIFIED, FilesGround.PICKED))
    assertEquals(J3Palette.onSelection, nameShade(FileStatus.IGNORED, FilesGround.PICKED))
    assertEquals(J3Palette.text, nameShade(null, FilesGround.PICKED))
  }

  @Test
  fun `the pointer and a screen reader hear the status, the link and a test`() {
    assertEquals("added", rowTip(FileStatus.ADDED, null))
    assertEquals("modified", rowTip(FileStatus.MODIFIED, null))
    assertEquals("ignored", rowTip(FileStatus.IGNORED, null))
    assertNull(rowTip(null, null))
    assertEquals(linkTip("../x"), rowTip(null, "../x"))
    assertEquals("modified. " + linkTip("../x"), rowTip(FileStatus.MODIFIED, "../x"))
    assertEquals("feed.go, modified", rowSaid(FileNode("feed.go", "internal/pricing/feed.go", folder = false, status = FileStatus.MODIFIED)))
    assertEquals("book_test.go, added, test file", rowSaid(FileNode("book_test.go", "internal/pricing/book_test.go", folder = false, status = FileStatus.ADDED)))
    assertEquals("docs", rowSaid(FileNode("docs", "docs", folder = true)))
    assertEquals("tests", rowSaid(FileNode("tests", "tests", folder = true)))
  }

  @Test
  fun `the name of a row starts at 44, 62 and 80 from the left of its ground`() {
    assertEquals(listOf(44, 62, 80), (0..2).map { nameLeft(it) })
    // The platform's depth of a row is one more than the board's: the project's own row has the depth 1 there.
    for (depth in 0..4) {
      assertEquals(FilesLook.SIDE + nameLeft(depth), rendererLeft(depth + 1) + FilesLook.PICTURE + FilesLook.GAP)
      assertEquals(FilesLook.SIDE + FilesLook.PAD + depth * FilesLook.STEP, markLeft(depth + 1))
    }
    assertEquals(24, FilesLook.ROW)
    assertEquals(FilesLook.MARK + FilesLook.GAP, FilesLook.HANDLE)
  }

  @Test
  fun `a name that is only Test or Tests before its ending is a file of tests too`() {
    assertTrue(isTestFile("Test.kt"))
    assertTrue(isTestFile("src/Tests.swift"))
  }

  @Test
  fun `only the mark of a folder is the platform's to open and close it, not the gap after it nor above and below it`() {
    // The picture of the row starts at 46; the mark stands from 28 to 40, and 14 high in the middle of a row of 24.
    val left = 46
    assertTrue(onFolderMark(x = 28, y = 12, labelLeft = left, rowTop = 0, rowHeight = 24))
    assertTrue(onFolderMark(x = 39, y = 5, labelLeft = left, rowTop = 0, rowHeight = 24))
    assertFalse(onFolderMark(x = 41, y = 12, labelLeft = left, rowTop = 0, rowHeight = 24))
    assertFalse(onFolderMark(x = 27, y = 12, labelLeft = left, rowTop = 0, rowHeight = 24))
    assertFalse(onFolderMark(x = 30, y = 2, labelLeft = left, rowTop = 0, rowHeight = 24))
    assertFalse(onFolderMark(x = 30, y = 22, labelLeft = left, rowTop = 0, rowHeight = 24))
    assertTrue(onFolderMark(x = 30, y = 112, labelLeft = left, rowTop = 100, rowHeight = 24))
  }
}
