package j3.ui.diff

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DiffColoursTest {
  @Test
  fun `the code of a file is coloured by the name of the file, wherever the diff comes from`() {
    // As Changes names a file, and as a commit of the Git log does: the same key.
    assertEquals("CheckpointTesting.kt", highlightAs("plugins/j3/testSrc/j3/checkpoints/CheckpointTesting.kt"))
    assertEquals("GoParser.kt", highlightAs("/Users/me/app/src/GoParser.kt"))
    assertEquals("GoParser.kt", highlightAs("GoParser.kt"))
    for (name in listOf("main.go", "index.php", "app.ts", "View.tsx", "README.md", "Dockerfile", "Makefile", "LICENSE", ".gitignore", "a.b.c.kt", "two words.go")) {
      assertEquals(name, highlightAs("some/folder/$name"), name)
      assertEquals(name, highlightAs(name), name)
    }
    // The name as it is: the platform tells `Dockerfile` and `dockerfile` apart by itself.
    assertEquals("dockerfile", highlightAs("docker/dockerfile"))
    // A path as another system writes it, and only such a path: a name here may hold that sign.
    assertEquals("Main.kt", highlightAs("C:\\work\\app\\Main.kt"))
    assertEquals("notes\\Dockerfile", highlightAs("src/notes\\Dockerfile"))
    assertEquals("a\\b.kt", highlightAs("a\\b.kt"))
    // A path that names no file gives nothing to colour by.
    assertEquals("", highlightAs(""))
    assertEquals("", highlightAs("some/folder/"))
  }

  @Test
  fun `the tab of a diff from the Git log is named as j3 names a diff tab`() {
    assertEquals("Commit 1a2b3c4 · GoParser.kt", logDiffTitle("Repository Diff: GoParser.kt", "1A2B3C4d5e6f7a8b9c0d1e2f3a4b5c6d7e8f9a0b"))
    assertEquals("Commit · GoParser.kt", logDiffTitle("Repository Diff: GoParser.kt", null))
    // What is no commit's name is not shown as one.
    assertEquals("Commit · GoParser.kt", logDiffTitle("Repository Diff: GoParser.kt", "(local)"))
    assertEquals("Commit · GoParser.kt", logDiffTitle("Repository Diff: GoParser.kt", "12ab"))
    assertEquals("Commit 1a2b3c4", logDiffTitle("Repository Diff", "1a2b3c4d5e"))
    assertEquals("Commit", logDiffTitle("Repository Diff", null))
    // A tab of another kind keeps the name it has.
    assertEquals(null, logDiffTitle("Diff: GoParser.kt", "1a2b3c4d5e"))
    assertEquals(null, logDiffTitle("Repository Differences", "1a2b3c4d5e"))
    assertEquals(null, logDiffTitle("GoParser.kt", null))
  }

  @Test
  fun `a side is named only when it has nothing to be coloured by and is not to be written in`() {
    assertEquals(true, namesSide(highlightFile = false, typed = false, writable = false))
    // A side j3 made itself, or one whose type the platform knows: as it is.
    assertEquals(false, namesSide(highlightFile = true, typed = false, writable = false))
    assertEquals(false, namesSide(highlightFile = false, typed = true, writable = false))
    // A side the user can write in keeps the file it has, or none: a stand-in that is only read would lock it.
    assertEquals(false, namesSide(highlightFile = false, typed = false, writable = true))
  }

  @Test
  fun `a side says by itself how it is coloured when its content, its file, or the type its stand-in was given says so`() {
    // The content has a type that says something: whatever file there is.
    assertEquals(true, sideTyped(contentSays = true, hasFile = false, standIn = false, given = null))
    // No file, and a content that says nothing: j3 names it.
    assertEquals(false, sideTyped(contentSays = false, hasFile = false, standIn = false, given = null))
    // A file on a disk is coloured as that file.
    assertEquals(true, sideTyped(contentSays = false, hasFile = true, standIn = false, given = null))
    // A stand-in that was given no type is told by the platform from its name: it is not asked here.
    assertEquals(true, sideTyped(contentSays = false, hasFile = true, standIn = true, given = null))
    assertEquals(true, sideTyped(contentSays = false, hasFile = true, standIn = true, given = true))
    // A stand-in that was given plain text, as the platform gives one for a name it does not know: j3 names it.
    assertEquals(false, sideTyped(contentSays = false, hasFile = true, standIn = true, given = false))
  }

  @Test
  fun `the commit of a preview of several files is the one all of them are of`() {
    assertEquals("1a2b3c4d5e", oneRevision(listOf("1a2b3c4d5e")))
    // A file that the commit removed has no right side of that commit: the others say it.
    assertEquals("1a2b3c4d5e", oneRevision(listOf(null, "1a2b3c4d5e", "1a2b3c4d5e")))
    assertEquals(null, oneRevision(listOf("1a2b3c4d5e", "ffff0000aa")))
    assertEquals(null, oneRevision(listOf(null)))
    assertEquals(null, oneRevision(emptyList()))
  }

  @Test
  fun `a stand-in file is kept only when it already has the name the side is coloured by`() {
    assertEquals(true, keepsStandIn("Main.kt", "Main.kt"))
    // A grammar is found by the name: a stand-in named Dockerfile.dev, given the type of a Dockerfile, would stay plain.
    assertEquals(false, keepsStandIn("Dockerfile.dev", "Dockerfile"))
    assertEquals(false, keepsStandIn("deploy", "a.sh"))
  }
}
