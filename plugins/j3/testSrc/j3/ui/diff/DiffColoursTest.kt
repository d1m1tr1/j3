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
    // A path as another system writes it.
    assertEquals("Main.kt", highlightAs("C:\\work\\app\\Main.kt"))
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
}
