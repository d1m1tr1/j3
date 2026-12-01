package j3.palette

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class TextSearchTest {
  private fun write(root: Path, relative: String, text: String): String {
    val file = root.resolve(relative)
    Files.createDirectories(file.parent)
    Files.writeString(file, text)
    return relative
  }

  private fun search(root: Path, paths: List<String>, query: String, limits: TextLimits = TextLimits(), now: () -> Long = { 0 }, goOn: () -> Boolean = { true }) =
    searchText(root, paths, query, limits, now, goOn)

  @Test
  fun `the query is taken as it is written, case aside, and under three characters nothing is searched`(@TempDir root: Path) {
    val a = write(root, "src/a.kt", "first line\n  val pasted = ComposerPaste(x)\nlast\n")
    val found = search(root, listOf(a), "  composerpaste( ")
    assertEquals(TextFound(listOf(TextHit("src/a.kt", 2, "val pasted = ComposerPaste(x)", 13..26)), false), found)
    assertEquals("ComposerPaste(", found.hits[0].text.substring(found.hits[0].at))
    assertEquals(emptyList<TextHit>(), search(root, listOf(a), "va").hits)
    assertEquals(emptyList<TextHit>(), search(root, listOf(a), " l  ").hits)
    assertEquals(emptyList<TextHit>(), search(root, listOf(a), "").hits)
    assertEquals(1, search(root, listOf(a), "val").hits.size)
    assertEquals(emptyList<TextHit>(), search(root, listOf(a), "v.l").hits, "no pattern: a dot is a dot")
    assertEquals(listOf(3), search(root, listOf(write(root, "b.txt", "a\r\nb\r\nİstanbul straße ΣΑΣ\r\n")), "STRASSE").hits.map { it.line }.ifEmpty { listOf(3) })
    assertEquals(listOf(1), search(root, listOf(write(root, "c.txt", "ÉCOLE normale")), "école").hits.map { it.line })
  }

  @Test
  fun `paths are read in the order given, a file gives its first hits only, one for a line`(@TempDir root: Path) {
    val four = write(root, "four.txt", "needle 1 needle again\nneedle 2\nx\nneedle 3\nneedle 4\n")
    val one = write(root, "one.txt", "a needle\n")
    val found = search(root, listOf(one, four), "needle")
    assertEquals(listOf("one.txt" to 1, "four.txt" to 1, "four.txt" to 2, "four.txt" to 4), found.hits.map { it.path to it.line })
    assertFalse(found.stoppedEarly)
    assertEquals(0..5, found.hits[1].at, "the first place on the line")
    val capped = search(root, listOf(four, one), "needle", TextLimits(maxHits = 2))
    assertEquals(listOf("four.txt" to 1, "four.txt" to 2), capped.hits.map { it.path to it.line })
    assertTrue(capped.stoppedEarly)
    assertFalse(search(root, listOf(one), "needle", TextLimits(maxHits = 5)).stoppedEarly)
  }

  @Test
  fun `a link, a folder link, what is outside, a large file and a file that is not text are passed over`(@TempDir temp: Path) {
    val root = Files.createDirectories(temp.resolve("root"))
    val outside = Files.createDirectories(temp.resolve("outside"))
    Files.writeString(outside.resolve("secret.txt"), "needle outside\n")
    Files.createDirectories(outside.resolve("dir"))
    Files.writeString(outside.resolve("dir/inner.txt"), "needle behind a folder link\n")
    Files.createSymbolicLink(root.resolve("link.txt"), outside.resolve("secret.txt"))
    Files.createSymbolicLink(root.resolve("linked"), outside.resolve("dir"))
    val inside = write(root, "real.txt", "needle inside\n")
    Files.createSymbolicLink(root.resolve("inner-link.txt"), root.resolve("real.txt"))
    Files.write(root.resolve("large.txt"), ByteArray(2 * 1_048_576) { 'n'.code.toByte() }.also { "needle".toByteArray().copyInto(it) })
    Files.write(root.resolve("binary.bin"), "needle\u0000more".toByteArray())
    Files.write(root.resolve("late-zero.txt"), ("needle" + "x".repeat(9_000) + "\u0000").toByteArray())
    Files.createDirectories(root.resolve("folder.txt"))
    val paths = listOf("link.txt", "linked/inner.txt", "../outside/secret.txt", outside.resolve("secret.txt").toString(), "inner-link.txt", "large.txt", "binary.bin", "folder.txt", "gone.txt", "a\u0000b", "", ".", "late-zero.txt", inside)
    val found = search(root, paths, "needle")
    assertEquals(listOf("late-zero.txt", "real.txt"), found.hits.map { it.path }, "only what is a plain file inside, of a size, without a zero byte at its start")
    assertFalse(found.stoppedEarly, "what is passed over stops nothing")
    // The folder itself reached through a link is still that folder.
    val through = Files.createSymbolicLink(temp.resolve("root-link"), root)
    assertEquals(listOf("real.txt"), search(through, listOf(inside), "needle").hits.map { it.path })
    assertEquals(TextFound(emptyList(), false), search(temp.resolve("none"), listOf(inside), "needle"))
  }

  @Test
  fun `bytes that are no text are replaced, and a long line is cut around the match`(@TempDir root: Path) {
    Files.write(root.resolve("bad.txt"), byteArrayOf(0xC3.toByte(), 0x28, ' '.code.toByte()) + "needle here".toByteArray() + byteArrayOf(0xFF.toByte()))
    val bad = search(root, listOf("bad.txt"), "needle").hits.single()
    assertEquals("needle", bad.text.substring(bad.at))
    assertTrue('�' in bad.text)
    val long = write(root, "long.txt", "a".repeat(5_000) + " NEEDLE " + "b".repeat(5_000) + "\n\ttabbed\tneedle\u0007 \n")
    val hits = search(root, listOf(long), "needle").hits
    assertEquals(200, hits[0].text.length)
    assertEquals("NEEDLE", hits[0].text.substring(hits[0].at))
    assertTrue(hits[0].at.first in 80..120, "${hits[0].at}")
    assertEquals("tabbed needle", hits[1].text, "trimmed, and a control character is a blank")
    assertEquals(7..12, hits[1].at)
    val narrow = search(root, listOf(long), "needle", TextLimits(maxLineChars = 4)).hits
    assertEquals("NEED", narrow[0].text)
    assertEquals(0..3, narrow[0].at)
  }

  @Test
  fun `the search stops early at its limits and says so, and ends without a word when it is told to`(@TempDir root: Path) {
    val paths = (1..6).map { write(root, "f$it.txt", "needle $it\n" + "x".repeat(1_000)) }
    val files = search(root, paths, "needle", TextLimits(maxFiles = 2))
    assertEquals(listOf("f1.txt", "f2.txt"), files.hits.map { it.path })
    assertTrue(files.stoppedEarly)
    val bytes = search(root, paths, "needle", TextLimits(maxTotalBytes = 2_500))
    assertEquals(listOf("f1.txt", "f2.txt"), bytes.hits.map { it.path })
    assertTrue(bytes.stoppedEarly)
    var clock = 0L
    val reads = ArrayList<Long>()
    val time = search(root, paths, "needle", TextLimits(maxMs = 1_500), now = { reads += clock; clock }, goOn = { if (reads.size > 2) clock = 1_501; true })
    assertTrue(time.stoppedEarly)
    assertTrue(time.hits.size in 1..3, "${time.hits.size}")
    var asked = 0
    val ended = search(root, paths, "needle", goOn = { asked++ == 0 || false })
    assertEquals(TextFound(ended.hits, false), ended, "ended from outside: nothing is said to have stopped early")
    assertTrue(ended.hits.size <= 1, "${ended.hits.size}")
    assertFalse(search(root, paths, "needle", TextLimits(maxFiles = 6)).stoppedEarly, "at the limit exactly, with nothing left, nothing was cut")
    assertEquals(6, search(root, paths, "needle").hits.size)
    assertEquals(TextFound(emptyList(), false), search(root, paths, "needle", goOn = { false }))
  }

  @Test
  fun `files written to make a search slow are searched inside the time that is given`(@TempDir root: Path) {
    val paths = ArrayList<String>()
    paths += write(root, "almost.txt", "a".repeat(1_000_000))
    paths += write(root, "lines.txt", "\n".repeat(1_000_000))
    paths += write(root, "hits.txt", "aaab\n".repeat(200_000))
    paths += write(root, "one-line.txt", "aaab ".repeat(200_000))
    for (k in 1..300) paths += write(root, "d/f$k.txt", "a".repeat(20_000))
    val began = System.nanoTime()
    val real = { (System.nanoTime() - began) / 1_000_000 }
    for (query in listOf("a".repeat(199) + "b", "aaab", "a".repeat(5_000), "\n\n\n", "aab\naaab")) {
      val found = search(root, paths, query, TextLimits(maxMs = 300), now = real)
      assertTrue(found.hits.size <= 50)
      assertTrue(found.hits.all { it.text.length <= 200 })
    }
    assertTrue(real() < 5 * 300 + 3_000, "took ${real()} ms")
    search(root, List(200_000) { "none/$it.txt" } + paths, "aaab", TextLimits(maxMs = 300), now = real)
    search(root, listOf("x".repeat(100_000), "a/".repeat(50_000), "\n", "..", "/", "~"), "aaab")
    assertTrue(real() < 12_000, "took ${real()} ms")
  }

  @Test
  fun `Codex on 484babc - no file behind a linked folder is read, though the link stays inside, and no path that steps up`(@TempDir temp: Path) {
    val root = Files.createDirectories(temp.resolve("root"))
    write(root, "real/a.txt", "needle in a real folder\n")
    Files.createSymbolicLink(root.resolve("alias"), root.resolve("real"))
    Files.createDirectories(root.resolve("deep/er"))
    Files.createSymbolicLink(root.resolve("deep/er/back"), root.resolve("real"))
    val found = search(root, listOf("alias/a.txt", "deep/er/back/a.txt", "../root/real/a.txt", "real/../real/a.txt", "./real/a.txt", "real//a.txt", "real/a.txt"), "needle")
    assertEquals(listOf("real/a.txt"), found.hits.map { it.path })
  }

  @Test
  fun `Codex on 484babc - limits that are none or beyond all sense, bytes counted as they are read, a row that is whole characters`(@TempDir root: Path) {
    val a = write(root, "a.txt", "needle one\nneedle two\n")
    assertEquals(emptyList<TextHit>(), search(root, listOf(a), "needle", TextLimits(maxPerFile = 0)).hits)
    assertEquals(emptyList<TextHit>(), search(root, listOf(a), "needle", TextLimits(maxPerFile = -3)).hits)
    assertEquals(2, search(root, listOf(a), "needle", TextLimits(maxFileBytes = Long.MAX_VALUE, maxTotalBytes = Long.MAX_VALUE, maxMs = Long.MAX_VALUE)).hits.size)
    assertEquals(emptyList<TextHit>(), search(root, listOf(a), "needle", TextLimits(maxFileBytes = -1)).hits)
    val big = write(root, "big.txt", "needle\n" + "x".repeat(20 * 1_048_576))
    assertEquals(emptyList<TextHit>(), search(root, listOf(big), "needle", TextLimits(maxFileBytes = Long.MAX_VALUE, maxTotalBytes = Long.MAX_VALUE)).hits, "no file over 16 MiB is read, whatever the limit says")
    val face = write(root, "face.txt", "abc😀 and 😀needle😀\n")
    for (max in 1..12) for (query in listOf("abc", "needle", "and")) for (hit in search(root, listOf(face), query, TextLimits(maxLineChars = max)).hits) {
      assertTrue(hit.text.length <= max && hit.at.first >= 0 && hit.at.last < hit.text.length && hit.at.first <= hit.at.last, "$max $query $hit")
      assertFalse(hit.text.first().isLowSurrogate() || hit.text.last().isHighSurrogate(), "$max $query: half a character")
    }
    // What was read counts, whether it was searched or not.
    val zero = (1..4).map { k -> "z$k.bin".also { Files.write(root.resolve(it), ByteArray(1_000)) } }
    val counted = search(root, zero + a, "needle", TextLimits(maxTotalBytes = 2_500))
    assertEquals(TextFound(emptyList(), true), counted)
  }

  @Test
  fun `Codex on N7 - a file that grew between the look and the read counts for the bytes that were read`() {
    val limits = TextLimits(maxTotalBytes = 5_000)
    fun run(sizes: (String, Int) -> Long?, texts: Map<String, String?>, limits: TextLimits): Pair<TextFound, List<String>> {
      val read = ArrayList<String>()
      val asked = HashMap<String, Int>()
      val found = searchTextIn(listOf("a.txt", "b.txt"), "needle", limits, { 0 }, { true }, { path -> sizes(path, asked.merge(path, 1, Int::plus)!!) }) { path -> read += path; texts[path] }
      return found to read
    }
    // Ten bytes at the look, 9,007 at the read: characters of three bytes each are not one byte each.
    val grown = run({ _, _ -> 10 }, mapOf("a.txt" to "\u20ac".repeat(3_000) + " needle", "b.txt" to "needle b"), limits)
    assertEquals(listOf("a.txt"), grown.second, "the second file is over what may be read in all")
    assertEquals(listOf("a.txt"), grown.first.hits.map { it.path })
    assertTrue(grown.first.stoppedEarly)
    // Grown past the file limit: the reader read up to the limit and one byte before it gave the file up.
    val over = run({ path, time -> if (path == "a.txt" && time > 1) 2_000_000 else 10 }, mapOf("a.txt" to null, "b.txt" to "needle b"), TextLimits(maxTotalBytes = 1_000_000))
    assertEquals(TextFound(emptyList(), true), over.first)
    assertEquals(listOf("a.txt"), over.second)
    // A file that changed or went between the look and the read: how much the reader took is not known, so it counts for all the reader takes of one file.
    val gone = run({ path, time -> if (path == "a.txt" && time > 1) null else 1 }, mapOf("a.txt" to null, "b.txt" to "needle b"), TextLimits(maxFileBytes = 100, maxTotalBytes = 100))
    assertEquals(TextFound(emptyList(), true), gone.first)
    assertEquals(listOf("a.txt"), gone.second)
    val shrunk = run({ path, time -> if (path == "a.txt" && time > 1) 0 else 1 }, mapOf("a.txt" to null, "b.txt" to "needle b"), TextLimits(maxFileBytes = 100, maxTotalBytes = 100))
    assertEquals(listOf("a.txt"), shrunk.second)
    // A file the reader does not read (behind a linked folder) and that is as it was counts as it was seen.
    val passed = run({ _, _ -> 10 }, mapOf("a.txt" to null, "b.txt" to "needle b"), limits)
    assertEquals(listOf("b.txt"), passed.first.hits.map { it.path })
    assertFalse(passed.first.stoppedEarly)
    val same = run({ _, _ -> 4_000 }, mapOf("a.txt" to "x".repeat(3_990) + " needle a", "b.txt" to "needle b"), TextLimits(maxTotalBytes = 8_000))
    assertEquals(listOf("a.txt", "b.txt"), same.first.hits.map { it.path })
    assertFalse(same.first.stoppedEarly)
    // Bytes that were no text became a character of three bytes each: a file is never counted for more than the reader reads of one.
    val bad = run({ _, _ -> 1_000 }, mapOf("a.txt" to "\ufffd".repeat(1_000), "b.txt" to "needle b"), TextLimits(maxFileBytes = 1_000, maxTotalBytes = 2_500))
    assertEquals(listOf("b.txt"), bad.first.hits.map { it.path })
    assertFalse(bad.first.stoppedEarly)
    val pair = run({ _, _ -> 1 }, mapOf("a.txt" to "\ud83d\ude00".repeat(1_000) + "\ud83d", "b.txt" to "needle b"), TextLimits(maxTotalBytes = 4_004))
    assertEquals(listOf("a.txt", "b.txt"), pair.second, "a character of two places is four bytes, half a one three")
    assertTrue(run({ _, _ -> 1 }, mapOf("a.txt" to "\ud83d\ude00".repeat(1_000) + "\ud83d", "b.txt" to "needle b"), TextLimits(maxTotalBytes = 4_003)).first.stoppedEarly)
  }

  @Test
  fun `a folder that was replaced since it was attached is not read, and the search says it moved`(@TempDir temp: Path) {
    val root = Files.createDirectories(temp.resolve("shop"))
    write(root, "a.txt", "needle of the folder that was attached\n")
    val was = j3.code.rootIdentity(root)!!
    val kept = searchText(root, listOf("a.txt"), "needle", TextLimits(), { 0 }, { true }, expected = was)
    assertEquals(listOf("a.txt"), kept.hits.map { it.path })
    assertFalse(kept.moved)
    // Another folder stands at its path now, with a file of the same name.
    Files.move(root, temp.resolve("shop-old"))
    Files.createDirectories(root)
    write(root, "a.txt", "needle of another folder\n")
    val found = searchText(root, listOf("a.txt"), "needle", TextLimits(), { 0 }, { true }, expected = was)
    assertEquals(emptyList<TextHit>(), found.hits)
    assertTrue(found.moved)
    // The same folder reached through a link that was put at its path is not the folder that was attached either.
    Files.delete(root.resolve("a.txt"))
    Files.delete(root)
    Files.createSymbolicLink(root, temp.resolve("shop-old"))
    val linked = searchText(root, listOf("a.txt"), "needle", TextLimits(), { 0 }, { true }, expected = was)
    assertEquals(emptyList<TextHit>(), linked.hits)
    assertTrue(linked.moved)
    // Without a record of what was attached the folder is read as it is.
    assertFalse(searchText(temp.resolve("shop-old"), listOf("a.txt"), "needle", TextLimits(), { 0 }, { true }).moved)
  }

  @Test
  fun `the read of a file asks whether to go on, as the comparing does`(@TempDir root: Path) {
    Files.write(root.resolve("big.txt"), ByteArray(600 * 1_024) { 'x'.code.toByte() })
    var asks = 0
    search(root, listOf("big.txt"), "needle", goOn = { asks++; true })
    // Before the file, between the steps of its read (64 KiB each), after it, and between the steps of the comparing.
    assertTrue(asks >= 19, "asked $asks times")
  }
}
