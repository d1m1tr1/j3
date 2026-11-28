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
    assertEquals(emptyList<List<String>>(), entries.conflicts(paths).values.toList())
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
    assertEquals(null, foldsCase(dir))
    Files.writeString(dir.resolve("123"), "x")
    assertEquals(null, foldsCase(dir))
    assertEquals(null, foldsCase(dir.resolve("gone")))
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
    assumeTrue(Files.exists(dir.resolve("a")), "this disk keeps A and a apart")
    assertEquals(true, foldsCase(dir))
    Files.createDirectories(dir.resolve("Dir/Sub"))
    Files.writeString(dir.resolve("Dir/x"), "x")
    Files.createLink(dir.resolve("Dir/y"), dir.resolve("Dir/x"))
    val entries = SameEntries(dir)
    val groups = entries.conflicts(listOf("A", "a", "b", "Dir/x", "dir/x", "dir/y", "DIR/Y", "Dir/Sub/new", "dir/sub/NEW", "dir/sub/other", "New", "new", "NEW"))
    assertEquals(listOf(listOf("A", "a"), listOf("Dir/x", "dir/x"), listOf("dir/y", "DIR/Y"), listOf("Dir/Sub/new", "dir/sub/NEW"), listOf("New", "new", "NEW")), groups.values.toList())
    assertEquals(entries.key("a"), groups.keys.first())
    // A file and a path inside it, under another name of the file: one entry cannot be both.
    assertEquals(mapOf(entries.key("Dir") to listOf("DIR", "dir/x", "Dir/Sub/new")), entries.conflicts(listOf("b", "DIR", "dir/x", "Dir/Sub/new")))
    assertEquals(mapOf(entries.key("gone") to listOf("Gone", "gone/in/it")), entries.conflicts(listOf("gone/in/it", "Gone", "other/in/it")))
    assertTrue(entries.within("dir/sub/other", setOf(entries.key("b"), entries.key("DIR"))))
    assertFalse(entries.within("dir/sub/other", setOf(entries.key("b"), entries.key("Dir/x"))))
    assertFalse(entries.within("dir/sub/other", emptySet()))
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
    assertEquals(listOf(listOf(composed, apart)), entries.conflicts(listOf(composed, apart, "cafe.txt")).values.toList())
    val missing = "na\u00efve"
    assertEquals(listOf(listOf(missing, Normalizer.normalize(missing, Normalizer.Form.NFD))), entries.conflicts(listOf(missing, Normalizer.normalize(missing, Normalizer.Form.NFD))).values.toList())
  }

  @Test
  fun `where the disk cannot be asked, names that differ in case or spelling are one entry`() {
    // Nothing with a letter to ask about: on any disk.
    val dir = Files.createTempDirectory("j3-entries").toRealPath()
    Files.createDirectories(dir.resolve("123"))
    val entries = SameEntries(dir)
    val composed = "caf\u00e9"
    val apart = Normalizer.normalize(composed, Normalizer.Form.NFD)
    assertEquals(
      listOf(listOf("New", "new"), listOf("123/Deep/x", "123/deep/x"), listOf(composed, apart)),
      entries.conflicts(listOf("New", "new", "other", "123/Deep/x", "123/deep/x", composed, apart)).values.toList(),
    )
  }

  @Test
  fun `each folder is asked for itself whether it folds case, and a folder that is not there is as the folder above it`() {
    val dir = Files.createTempDirectory("j3-entries").toRealPath()
    Files.createDirectories(dir.resolve("folds/keeps"))
    Files.createDirectories(dir.resolve("keeps"))
    Files.writeString(dir.resolve("file"), "x")
    // As a folder on another disk answers: by its own name here.
    val entries = SameEntries(dir) { folder -> folder.fileName.toString() == "folds" }
    val paths = listOf(
      "New", "new", "keeps/New", "keeps/new", "gone/New", "gone/new", "file/New", "file/new", "folds/keeps/New", "folds/keeps/new",
      "folds/New", "folds/new", "folds/gone/deep/New", "folds/gone/deep/new", "folds/Gone/x",
    )
    assertEquals(listOf(listOf("folds/New", "folds/new"), listOf("folds/gone/deep/New", "folds/gone/deep/new")), entries.conflicts(paths).values.toList())
    assertEquals(entries.key("folds/gone"), entries.key("folds/Gone"))
  }
}
