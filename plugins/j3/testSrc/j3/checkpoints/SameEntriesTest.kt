package j3.checkpoints

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.text.Normalizer

/** Which names are one entry on the disk. Every file here is in a temporary folder. */
class SameEntriesTest {
  @Test
  fun `names that the disk keeps apart are entries of their own, also two names for the same bytes`() {
    val dir = Files.createTempDirectory("j3-entries").toRealPath()
    Files.writeString(dir.resolve("x.txt"), "x")
    Files.createLink(dir.resolve("y.txt"), dir.resolve("x.txt"))
    Files.createDirectories(dir.resolve("src"))
    Files.writeString(dir.resolve("src/a.txt"), "a")
    Files.createLink(dir.resolve("src/b.txt"), dir.resolve("x.txt"))
    val entries = SameEntries(dir)
    val paths = listOf("x.txt", "y.txt", "src/a.txt", "src/b.txt", "src/gone.txt", "gone/a.txt", "gone/b.txt", "x.txt")
    assertEquals(emptyList<List<String>>(), entries.groups(paths))
    assertEquals(7, paths.map { entries.key(it) }.distinct().size)
    assertTrue(entries.atOrIn("src/a.txt", entries.key("src")))
    assertTrue(entries.atOrIn("src", entries.key("src")))
    assertFalse(entries.atOrIn("src2/a.txt", entries.key("src")))
    assertFalse(entries.atOrIn("x.txt", entries.key("src")))
  }

  @Test
  fun `the disk is asked whether it folds case, and nothing is made for that`() {
    val dir = Files.createTempDirectory("j3-entries").toRealPath()
    // Nothing with a letter to ask about.
    assertFalse(foldsCase(dir))
    Files.writeString(dir.resolve("123"), "x")
    assertFalse(foldsCase(dir))
    Files.writeString(dir.resolve("Name.txt"), "x")
    val folds = Files.exists(dir.resolve("nAME.TXT"))
    assertEquals(folds, foldsCase(dir))
    Files.createDirectories(dir.resolve(".git"))
    assertEquals(folds, foldsCase(dir))
    assertEquals(listOf(".git", "123", "Name.txt"), Files.list(dir).use { all -> all.map { it.fileName.toString() }.sorted().toList() })
  }

  @Test
  fun `on a disk that folds case, names that differ in case are one entry`() {
    val dir = Files.createTempDirectory("j3-entries").toRealPath()
    Files.writeString(dir.resolve("A"), "x")
    assumeTrue(foldsCase(dir), "this disk keeps A and a apart")
    Files.createDirectories(dir.resolve("Dir/Sub"))
    Files.writeString(dir.resolve("Dir/x"), "x")
    Files.createLink(dir.resolve("Dir/y"), dir.resolve("Dir/x"))
    val entries = SameEntries(dir)
    val groups = entries.groups(listOf("A", "a", "b", "Dir/x", "dir/x", "dir/y", "DIR/Y", "Dir/Sub/new", "dir/sub/NEW", "dir/sub/other", "New", "new", "NEW", "Dir"))
    assertEquals(listOf(listOf("A", "a"), listOf("Dir/x", "dir/x"), listOf("dir/y", "DIR/Y"), listOf("Dir/Sub/new", "dir/sub/NEW"), listOf("New", "new", "NEW")), groups)
    // What lies in an entry lies in it under each of its names.
    assertTrue(entries.atOrIn("DIR/sub/other", entries.key("Dir")))
    assertTrue(entries.atOrIn("a", entries.key("A")))
    assertFalse(entries.atOrIn("ab", entries.key("A")))
  }

  @Test
  fun `two spellings of one letter are one entry where the disk takes them for one`() {
    val dir = Files.createTempDirectory("j3-entries").toRealPath()
    val composed = "caf\u00e9.txt"
    val apart = Normalizer.normalize(composed, Normalizer.Form.NFD)
    Files.writeString(dir.resolve(composed), "x")
    assumeTrue(Files.exists(dir.resolve(apart)), "this disk keeps the two spellings apart")
    val entries = SameEntries(dir)
    assertEquals(listOf(listOf(composed, apart)), entries.groups(listOf(composed, apart, "cafe.txt")))
    val missing = "na\u00efve"
    assertEquals(listOf(listOf(missing, Normalizer.normalize(missing, Normalizer.Form.NFD))), entries.groups(listOf(missing, Normalizer.normalize(missing, Normalizer.Form.NFD))))
  }
}
