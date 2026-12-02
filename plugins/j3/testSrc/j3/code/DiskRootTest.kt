package j3.code

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime

class DiskRootTest {
  /** A parser for these tests: a line `def Name` declares Name, a line `open` leaves the file broken. */
  private val parsed = ArrayList<String>()
  private val parser = LanguageParser { text, name ->
    parsed += name
    val decls = text.lines().mapIndexedNotNull { i, line -> if (line.startsWith("def ")) decl(line.substring(4).trim(), line = i + 1) else null }
    FileSymbols(Lang.GO, null, decls, emptyList(), emptyList(), text.lines().any { it == "open" })
  }
  private val parserOf: (String) -> LanguageParser? = { if (langOf(it) != null) parser else null }
  private val limits = IndexLimits()

  private fun write(root: Path, relative: String, text: String, modified: Long? = null) {
    val file = root.resolve(relative)
    Files.createDirectories(file.parent)
    Files.writeString(file, text)
    if (modified != null) Files.setLastModifiedTime(file, FileTime.fromMillis(modified))
  }

  private fun link(link: Path, target: Path): Boolean = try {
    Files.createSymbolicLink(link, target)
    true
  }
  catch (_: Exception) {
    false
  }

  @Test
  fun `a file empty for a moment keeps its names for a while, as a broken one does`(@TempDir dir: Path) {
    val root = Files.createDirectories(dir.resolve("repo"))
    val go: (String) -> LanguageParser? = { if (langOf(it) == Lang.GO) j3.code.go.GoParser else null }
    write(root, "a.go", "package a\n\nfunc A() {}\n", 1_000)
    val first = refreshDisk(root, null, go, limits, now = 10_000)
    assertEquals(1, first.index.named("A").size)
    write(root, "a.go", "", 2_000)
    val emptied = refreshDisk(root, first, go, limits, now = 20_000)
    assertEquals(1, emptied.index.named("A").size, "an agent's file truncated before it is written again")
    write(root, "a.go", "", 3_000)
    val later = refreshDisk(root, emptied, go, limits, now = 80_000)
    assertEquals(0, later.index.named("A").size, "still empty a minute later: the names are gone")
  }

  @Test
  fun `a file changed after the build is parsed again, an unchanged one is not`(@TempDir dir: Path) {
    val root = Files.createDirectories(dir.resolve("repo"))
    write(root, "a.go", "def A\n", 1_000)
    write(root, "pkg/b.go", "def B\n", 1_000)
    write(root, "notes.md", "def Notes\n")
    val first = refreshDisk(root, null, parserOf, limits, now = 10_000)
    assertEquals(listOf("a.go", "pkg/b.go"), parsed)
    assertEquals(2, first.parsed)
    assertEquals(root.toString(), first.index.root)
    assertEquals(1, first.index.named("A").size)
    assertEquals(emptyList<Target>(), first.index.named("Notes"))

    parsed.clear()
    val same = refreshDisk(root, first, parserOf, limits, now = 20_000)
    assertEquals(emptyList<String>(), parsed)
    assertEquals(0, same.parsed)
    assertEquals(1, same.index.named("B").size)

    write(root, "pkg/b.go", "def B2\n", 2_000)
    Files.delete(root.resolve("a.go"))
    val next = refreshDisk(root, same, parserOf, limits, now = 30_000)
    assertEquals(listOf("pkg/b.go"), parsed)
    assertEquals(emptyList<Target>(), next.index.named("B"))
    assertEquals(emptyList<Target>(), next.index.named("A"))
    assertEquals(listOf("pkg/b.go"), next.index.named("B2").map { it.relative })
  }

  @Test
  fun `a link is never read, to a file or to a folder`(@TempDir dir: Path) {
    val root = Files.createDirectories(dir.resolve("repo"))
    val outside = Files.createDirectories(dir.resolve("outside"))
    write(outside, "secret.go", "def OutsideMarker\n")
    write(outside, "deep/more.go", "def DeepMarker\n")
    write(root, "a.go", "def A\n")
    assumeTrue(link(root.resolve("link.go"), outside.resolve("secret.go")))
    assumeTrue(link(root.resolve("linked"), outside))
    assumeTrue(link(root.resolve("inner.go"), root.resolve("a.go")))

    val listed = listDisk(root).files
    assertEquals(listOf("a.go" to false, "inner.go" to true, "link.go" to true, "linked" to true), listed.map { it.relative to it.link })

    val state = refreshDisk(root, null, parserOf, limits, now = 1)
    assertEquals(listOf("a.go"), parsed)
    assertEquals(emptyList<Target>(), state.index.named("OutsideMarker"))
    assertEquals(emptyList<Target>(), state.index.named("DeepMarker"))
    assertEquals(Skip.LINK, state.skipped["link.go"])
    assertEquals(Skip.LINK, state.skipped["inner.go"])

    val reader = DiskReader(root, listed.map { it.relative })
    assertEquals("def A\n", reader.read("a.go"))
    assertNull(reader.read("link.go"))
    assertNull(reader.read("inner.go"), "a link is not read even when it stays inside")
    assertNull(reader.read("linked/secret.go"), "nor a file behind a linked folder")
    assertNull(reader.read("linked/deep/more.go"))
    assertEquals(emptyList<String>(), reader.list("linked"))
    assertNull(reader.read("../outside/secret.go"))
    assertNull(reader.read(outside.resolve("secret.go").toString()))
    assertEquals(emptyList<String>(), reader.list(".."))
  }

  @Test
  fun `a file over the cap is skipped and said`(@TempDir dir: Path) {
    val root = Files.createDirectories(dir.resolve("repo"))
    write(root, "big.go", "def Big\n" + "// filler\n".repeat(110_000))
    write(root, "min.js", "def Min;" + "x".repeat(6_000))
    write(root, "gen.go", "// Code generated by tool. DO NOT EDIT.\ndef Gen\n")
    write(root, "ok.go", "def Ok\n")
    val state = refreshDisk(root, null, parserOf, limits, now = 1)
    assertEquals(listOf("ok.go"), parsed)
    assertEquals(mapOf("big.go" to Skip.TOO_LARGE, "min.js" to Skip.LONG_LINE, "gen.go" to Skip.GENERATED), state.skipped)
    assertNull(DiskReader(root, emptyList()).read("big.go"))
    assertFalse(state.index.capped)

    val capped = refreshDisk(root, null, parserOf, IndexLimits(maxFiles = 0), now = 1)
    assertTrue(capped.index.capped)
    assertEquals(emptyList<String>(), capped.index.paths().toList())
  }

  @Test
  fun `a vendored folder is not walked, yet one of its files can be read`(@TempDir dir: Path) {
    val root = Files.createDirectories(dir.resolve("repo"))
    write(root, "src/a.js", "def A\n")
    write(root, "node_modules/x/index.js", "def X\n")
    write(root, "node_modules/x/package.json", "{}")
    write(root, "package.json", "{}")
    write(root, "web/package.json", "{}")
    write(root, ".git/config.js", "def Git\n")
    val listed = listDisk(root).files.map { it.relative }
    assertEquals(listOf("package.json", "src/a.js", "web/package.json"), listed)
    val state = refreshDisk(root, null, parserOf, limits, now = 1)
    assertEquals(listOf("src/a.js"), parsed)
    assertEquals(listOf("package.json", "web/package.json"), state.index.find("package.json"))
    assertEquals(listOf("index.js", "package.json"), state.index.list("node_modules/x"))
    assertEquals("{}", state.index.read("node_modules/x/package.json"))
    assertEquals(listOf("X"), state.index.vendored("node_modules/x/index.js")?.decls?.map { it.name })
    assertEquals(emptyList<Target>(), state.index.named("X"))
  }

  @Test
  fun `a file that breaks keeps its names for a minute`(@TempDir dir: Path) {
    val root = Files.createDirectories(dir.resolve("repo"))
    write(root, "a.go", "def A\ndef B\n", 1_000)
    val clean = refreshDisk(root, null, parserOf, limits, now = 100_000)
    write(root, "a.go", "def A\nopen\n", 2_000)
    val broken = refreshDisk(root, clean, parserOf, limits, now = 105_000)
    assertEquals(listOf("A", "B"), broken.index.file("a.go")?.decls?.map { it.name })
    assertTrue(broken.index.entry("a.go")!!.stale)
    assertEquals(1, broken.index.named("B").size)

    parsed.clear()
    val later = refreshDisk(root, broken, parserOf, limits, now = 170_000)
    assertEquals(listOf("a.go"), parsed, "an unchanged file whose kept names ran out is looked at again")
    assertEquals(listOf("A"), later.index.file("a.go")?.decls?.map { it.name })
    assertEquals(emptyList<Target>(), later.index.named("B"))

    write(root, "a.go", "def A\ndef C\n", 3_000)
    val again = refreshDisk(root, later, parserOf, limits, now = 180_000)
    assertEquals(listOf("A", "C"), again.index.file("a.go")?.decls?.map { it.name })
    assertFalse(again.index.entry("a.go")!!.stale)
  }

  @Test
  fun `a root that is not there gives an empty index`(@TempDir dir: Path) {
    val state = refreshDisk(dir.resolve("none"), null, parserOf, limits, now = 1)
    assertEquals(emptyList<String>(), state.index.paths().toList())
    assertEquals(emptyList<Listed>(), listDisk(dir.resolve("none")).files)
  }

  @Test
  fun `a root that is itself a link is not read`(@TempDir dir: Path) {
    val outside = Files.createDirectories(dir.resolve("outside"))
    write(outside, "secret.go", "def OutsideMarker\n")
    write(outside, "sub/more.go", "def More\n")
    val root = dir.resolve("repo")
    assumeTrue(link(root, outside))
    assertEquals(emptyList<Listed>(), listDisk(root).files)
    val reader = DiskReader(root, listOf("secret.go"))
    assertNull(reader.read("secret.go"))
    assertEquals(emptyList<String>(), reader.list(""))
    assertEquals(emptyList<String>(), reader.list("sub"))
    val state = refreshListed(root, listOf(Listed("secret.go", 10, 1, false, null)), null, parserOf, limits, now = 1)
    assertEquals(emptyList<Target>(), state.index.named("OutsideMarker"))
  }

  @Test
  fun `a listing that was cut says so and drops nothing`(@TempDir dir: Path) {
    val root = Files.createDirectories(dir.resolve("repo"))
    for (name in listOf("a.go", "b.go", "c.go")) write(root, name, "def ${name.first().uppercase()}\n", 1_000)
    val cut = listDisk(root, limit = 2)
    assertFalse(cut.complete)
    assertEquals(2, cut.files.size)
    for (i in 1..30) Files.createDirectories(root.resolve("empty/d$i"))
    assertFalse(listDisk(root, limit = 10).complete, "folders count against the limit too")
    val whole = listDisk(root)
    assertTrue(whole.complete)

    val first = refreshDisk(root, null, parserOf, limits, now = 1)
    assertEquals(3, first.index.paths().size)
    val partial = refreshListed(root, whole.files.filter { it.relative != "c.go" }, first, parserOf, limits, now = 2, complete = false)
    assertEquals(1, partial.index.named("C").size, "a file missing from a cut listing is not taken for deleted")
    assertTrue(partial.index.capped)
    val full = refreshListed(root, whole.files.filter { it.relative != "c.go" }, partial, parserOf, limits, now = 3, complete = true)
    assertEquals(emptyList<Target>(), full.index.named("C"))
    assertFalse(full.index.capped)
  }

  @Test
  fun `a file that cannot be read keeps what was known of it and is tried again`(@TempDir dir: Path) {
    val root = Files.createDirectories(dir.resolve("repo"))
    write(root, "a.go", "def A\n", 1_000)
    val first = refreshDisk(root, null, parserOf, limits, now = 1)
    write(root, "a.go", "def A2\n", 2_000)
    val file = root.resolve("a.go").toFile()
    assumeTrue(file.setReadable(false) && !Files.isReadable(root.resolve("a.go")))
    val second = try {
      refreshDisk(root, first, parserOf, limits, now = 2)
    }
    finally {
      file.setReadable(true)
    }
    assertEquals(1, second.index.named("A").size, "the earlier names stay while the file cannot be read")
    Files.setLastModifiedTime(root.resolve("a.go"), FileTime.fromMillis(2_000))
    val third = refreshDisk(root, second, parserOf, limits, now = 3)
    assertEquals(emptyList<Target>(), third.index.named("A"))
    assertEquals(1, third.index.named("A2").size, "read again once it can be, though its stamp did not change")
  }

  @Test
  fun `a language without a parser does not use up the cap`(@TempDir dir: Path) {
    val root = Files.createDirectories(dir.resolve("repo"))
    write(root, "a.java", "def J\n")
    write(root, "b.go", "def G\n")
    val onlyGo: (String) -> LanguageParser? = { if (langOf(it) == Lang.GO) parser else null }
    val state = refreshDisk(root, null, onlyGo, IndexLimits(maxFiles = 1), now = 1)
    assertEquals(listOf("b.go"), state.index.paths().toList())
    assertFalse(state.index.capped)
  }

  @Test
  fun `each file is parsed as it is read, none is held back for later`(@TempDir dir: Path) {
    val root = Files.createDirectories(dir.resolve("repo"))
    write(root, "a.go", "def A\n")
    write(root, "b.go", "def B\n")
    // The parser of a.go removes b.go: a refresh that had read every text beforehand would still parse it.
    val deleting = LanguageParser { text, name ->
      if (name == "a.go") Files.deleteIfExists(root.resolve("b.go"))
      parser.parse(text, name)
    }
    val state = refreshDisk(root, null, { deleting }, limits, now = 1)
    assertEquals(listOf("a.go"), parsed)
    assertEquals(emptyList<Target>(), state.index.named("B"))
  }

  @Test
  fun `a folder that cannot be listed is not taken for emptied`(@TempDir dir: Path) {
    val root = Files.createDirectories(dir.resolve("repo"))
    write(root, "sub/a.go", "def A\n", 1_000)
    write(root, "b.go", "def B\n", 1_000)
    val first = refreshDisk(root, null, parserOf, limits, now = 1)
    val sub = root.resolve("sub").toFile()
    assumeTrue(sub.setReadable(false) && sub.setExecutable(false) && !Files.isReadable(root.resolve("sub")))
    val second = try {
      assertFalse(listDisk(root).complete)
      refreshDisk(root, first, parserOf, limits, now = 2)
    }
    finally {
      sub.setReadable(true)
      sub.setExecutable(true)
    }
    assertEquals(1, second.index.named("A").size)
    assertTrue(second.index.capped)
  }

  @Test
  fun `a cut listing does not grow the index past its cap`(@TempDir dir: Path) {
    val root = Files.createDirectories(dir.resolve("repo"))
    write(root, "a.go", "def A\n", 1_000)
    write(root, "b.go", "def B\n", 1_000)
    val one = IndexLimits(maxFiles = 1)
    val all = listDisk(root).files
    val first = refreshListed(root, all.filter { it.relative == "a.go" }, null, parserOf, one, now = 1)
    val second = refreshListed(root, all.filter { it.relative == "b.go" }, first, parserOf, one, now = 2, complete = false)
    assertEquals(listOf("a.go"), second.index.paths().toList(), "the kept file holds the one place")
    assertTrue(second.index.capped)
  }

  @Test
  fun `a file that cannot be read takes no place from one that can`(@TempDir dir: Path) {
    val root = Files.createDirectories(dir.resolve("repo"))
    write(root, "b.go", "def B\n", 1_000)
    val one = IndexLimits(maxFiles = 1)
    val first = refreshDisk(root, null, parserOf, one, now = 1)
    write(root, "a.go", "def A\n", 1_000)
    val file = root.resolve("a.go").toFile()
    assumeTrue(file.setReadable(false) && !Files.isReadable(root.resolve("a.go")))
    val second = try {
      refreshDisk(root, first, parserOf, one, now = 2)
    }
    finally {
      file.setReadable(true)
    }
    assertEquals(listOf("b.go"), second.index.paths().toList())
    assertEquals(1, second.index.named("B").size)
  }

  @Test
  fun `speed of a refresh from the disk`(@TempDir dir: Path) {
    val root = Files.createDirectories(dir.resolve("repo"))
    // A sample that is a generated file would make every file that starts with it be skipped.
    val samples = j3.code.go.GO_SHOP.filterKeys { it.endsWith(".go") }.values.filter { !generatedByHead(it) }.map { it.replace("Save", "SaveNAME").replace("helper", "helperNAME") }
    val count = 1_500
    var bytes = 0L
    for (i in 0 until count) {
      val text = synthetic(samples, 8_000, i)
      bytes += text.toByteArray().size
      write(root, "pkg${i % 50}/sub${i % 7}/file$i.go", text)
    }
    val go: (String) -> LanguageParser? = { if (langOf(it) == Lang.GO) j3.code.go.GoParser else null }
    val started = System.nanoTime()
    val first = refreshDisk(root, null, go, limits, now = 1_000)
    val seconds = (System.nanoTime() - started) / 1e9
    val again = System.nanoTime()
    val second = refreshDisk(root, first, go, limits, now = 2_000)
    val unchanged = (System.nanoTime() - again) / 1_000_000
    println("j3 nav speed disk: $count files, ${bytes / 1_000} kB, ${"%.0f".format(count / seconds)} files/s, ${"%.1f".format(bytes / 1e6 / seconds)} MB/s, unchanged again in $unchanged ms")
    val stepwise = Files.newDirectoryStream(root).use { it is java.nio.file.SecureDirectoryStream<*> }
    println("j3 nav disk: folders are opened step by step without links: $stepwise")
    assertEquals(count, first.parsed)
    assertEquals(0, second.parsed)
    assertTrue(bytes / 1e6 / seconds > 0.5, "slower than 0.5 MB/s")
  }

  @Test
  fun `a root that is a link is not entered however its path is spelled`(@TempDir dir: Path) {
    val outside = Files.createDirectories(dir.resolve("outside"))
    write(outside, "secret.go", "def OutsideMarker\n")
    assumeTrue(link(dir.resolve("link"), outside))
    for (spelled in listOf(dir.resolve("link"), dir.resolve("link").resolve("."), dir.resolve("x").resolve("..").resolve("link"))) {
      assertEquals(emptyList<Listed>(), listDisk(spelled).files, "listed through $spelled")
      assertNull(DiskReader(spelled, listOf("secret.go")).read("secret.go"), "read through $spelled")
      assertEquals(emptyList<String>(), DiskReader(spelled, emptyList()).list(""))
    }
  }

  @Test
  fun `where folders cannot be opened step by step nothing is read`(@TempDir dir: Path) {
    val root = Files.createDirectories(dir.resolve("repo"))
    write(root, "sub/a.go", "package a\n")
    write(root, "top.go", "package a\n")
    val listed = listOf("sub/a.go", "top.go")
    assertEquals("package a\n", DiskReader(root, listed).read("sub/a.go"))
    // A check before and one after cannot hold a folder that is swapped for a link in between: such a system gets no index.
    val plain = DiskReader(root, listed, stepwise = false)
    assertEquals(null, plain.read("sub/a.go"))
    assertEquals(null, plain.read("top.go"))
    assertEquals(emptyList<String>(), plain.list("sub"))
    assertEquals(listOf("top.go"), plain.find("top.go"), "what the listing gave is still answered")
  }

  // --- Codex on N0.7 ----------------------------------------------------------------------------------------------

  @Test
  fun `a root that is another folder by the time it was read gives nothing of the folder that was there`(@TempDir dir: Path) {
    val root = Files.createDirectories(dir.resolve("shop"))
    Files.createDirectories(root.resolve("store"))
    Files.writeString(root.resolve("store/store.go"), "package store\n")
    assertEquals("package store\n", DiskReader(root, emptyList()).read("store/store.go"))
    assertEquals(listOf("store.go"), DiskReader(root, emptyList()).list("store"))
    // The folder is moved away and another one of the same shape put at its path, after the root was opened.
    var swaps = 0
    fun swap() {
      val aside = dir.resolve("aside${swaps++}")
      Files.move(root, aside)
      Files.createDirectories(root.resolve("store"))
      Files.writeString(root.resolve("store/store.go"), "package other\n")
    }
    assumeTrue(Files.newDirectoryStream(root).use { it is java.nio.file.SecureDirectoryStream<*> })
    assertNull(DiskReader(root, emptyList(), afterOpen = ::swap).read("store/store.go"))
    assertEquals(emptyList<String>(), DiskReader(root, emptyList(), afterOpen = ::swap).list("store"))
    assertEquals(2, swaps)
  }

  @Test
  fun `a read in steps asks before each step, and is given up when the answer is no`(@TempDir root: Path) {
    Files.write(root.resolve("big.txt"), ByteArray(300 * 1_024) { 'x'.code.toByte() })
    val reader = DiskReader(root, emptyList())
    var asks = 0
    assertEquals(300 * 1_024, reader.read("big.txt") { asks++; true }?.length)
    assertTrue(asks >= 5, "asked $asks times for 300 KiB in steps of 64")
    asks = 0
    assertNull(reader.read("big.txt") { ++asks < 2 })
    assertEquals(2, asks, "nothing more is read after the no")
    // The limit holds for a read in steps too.
    assertNull(DiskReader(root, emptyList(), IndexLimits(maxFileBytes = 100_000)).read("big.txt") { true })
    assertNull(reader.read("gone.txt") { true })
  }
}
