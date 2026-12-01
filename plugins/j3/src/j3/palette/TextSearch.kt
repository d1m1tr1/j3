package j3.palette

import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/*
 * Text inside files, for the palette's Text tab: j3's own reader over the paths the file listing gave. It starts
 * no program, so nothing a repository configures can run; it can be ended between two reads; its limits are its
 * own. A file's content is anyone's: it is only ever compared and cut, in time that the limits bound.
 */

data class TextLimits(val maxFiles: Int = 5_000, val maxFileBytes: Long = 1_048_576, val maxTotalBytes: Long = 67_108_864, val maxMs: Long = 1_500, val maxHits: Int = 50, val maxPerFile: Int = 3, val maxLineChars: Int = 200)

/**
 * One line that holds the query: the [path] as it was given, the [line] counted from 1, the line's [text] trimmed
 * and cut around the match, and where in that text the match stands ([at]). What the palette makes its text row of.
 */
data class TextHit(val path: String, val line: Int, val text: String, val at: IntRange)

/** What a search found, and whether it stopped at one of its limits before all was read ([stoppedEarly]). */
data class TextFound(val hits: List<TextHit>, val stoppedEarly: Boolean)

private const val QUERY_MAX = 1_000
private const val PATH_MAX = 4_096
private const val READ_STEP = 65_536
private const val ZERO_LOOKED_AT = 8_192

/** A letter without its case, as far as one character goes. */
private fun folded(c: Char): Char = Character.toLowerCase(Character.toUpperCase(c))

private fun blank(c: Char): Boolean = c <= ' ' || c == '\u007f' || c.isWhitespace()

/**
 * The lines of the files [paths] (relative to [folder], read in the order given) that hold [query]: taken as it is
 * written, case aside, trimmed; under 3 characters, or with a line break in it, nothing is searched.
 *
 * A path is read only when it is a regular file, looked at without following a link, whose real path lies under
 * the folder's real path: a link, a file behind a linked folder, a path that steps out are passed over. So are a
 * file over [TextLimits.maxFileBytes] and one with a zero byte in its first 8 KiB. Text is read as UTF-8, bad bytes
 * replaced. A file gives at most [TextLimits.maxPerFile] hits, the first ones, one for a line.
 *
 * The search stops with `stoppedEarly` at [TextLimits.maxHits], [TextLimits.maxFiles], [TextLimits.maxTotalBytes]
 * or [TextLimits.maxMs] (by [nowMs]) when more was left to do. [goOn] is asked before each file and after each
 * 64 KiB read or compared; false ends the search with what was found and no word of stopping early. Never throws
 * for what a path or a file holds.
 */
fun searchText(folder: Path, paths: List<String>, query: String, limits: TextLimits = TextLimits(), nowMs: () -> Long, goOn: () -> Boolean): TextFound {
  val asked = if (query.length > 4 * QUERY_MAX) "" else query.trim()
  if (asked.length < 3 || asked.length > QUERY_MAX || asked.any { it == '\n' || it == '\r' }) return TextFound(emptyList(), false)
  val needle = CharArray(asked.length) { folded(asked[it]) }
  val real = try {
    folder.toRealPath()
  }
  catch (_: IOException) {
    return TextFound(emptyList(), false)
  }
  catch (_: SecurityException) {
    return TextFound(emptyList(), false)
  }
  val hits = ArrayList<TextHit>()
  val began = nowMs()
  var files = 0
  var total = 0L
  val shown = maxOf(limits.maxLineChars, 1)
  for (path in paths) {
    if (!goOn()) return TextFound(hits, false)
    if (nowMs() - began > limits.maxMs) return TextFound(hits, true)
    if (path.isEmpty() || path.length > PATH_MAX || path.startsWith("/") || path.indexOf('\u0000') >= 0) continue
    val bytes = try {
      val file = folder.resolve(path)
      val facts = Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
      if (!facts.isRegularFile || facts.size() > limits.maxFileBytes) continue
      if (!file.toRealPath().startsWith(real)) continue
      // Another file is there to read: at a limit, this is where the search says it stopped.
      if (files >= limits.maxFiles || total + facts.size() > limits.maxTotalBytes) return TextFound(hits, true)
      files++
      val cap = minOf(limits.maxFileBytes + 1, Int.MAX_VALUE - 16L).toInt()
      val out = java.io.ByteArrayOutputStream(minOf(facts.size(), cap.toLong()).toInt().coerceAtLeast(16))
      Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { input ->
        val step = ByteArray(READ_STEP)
        while (out.size() < cap) {
          val read = input.read(step, 0, minOf(step.size, cap - out.size()))
          if (read < 0) break
          out.write(step, 0, read)
          if (!goOn()) return TextFound(hits, false)
        }
      }
      // It grew past the limit while it was read.
      if (out.size() > limits.maxFileBytes) continue
      out.toByteArray()
    }
    catch (_: IOException) {
      continue
    }
    catch (_: InvalidPathException) {
      continue
    }
    catch (_: SecurityException) {
      continue
    }
    total += bytes.size
    var zero = false
    for (k in 0 until minOf(bytes.size, ZERO_LOOKED_AT)) if (bytes[k] == 0.toByte()) {
      zero = true
      break
    }
    if (zero) continue
    val text = String(bytes, Charsets.UTF_8)
    val n = text.length
    val m = needle.size
    var line = 1
    var lineStart = 0
    var inFile = 0
    var at = 0
    var sinceAsked = 0
    while (at + m <= n) {
      val c = text[at]
      if (c == '\n') {
        line++
        lineStart = at + 1
        at++
        continue
      }
      // A file written to make every place look like a match is still left when the time is up.
      sinceAsked += 1
      if (sinceAsked >= READ_STEP) {
        sinceAsked = 0
        if (!goOn()) return TextFound(hits, false)
        if (nowMs() - began > limits.maxMs) return TextFound(hits, true)
      }
      var same = folded(c) == needle[0]
      if (same) {
        var k = 1
        while (k < m && folded(text[at + k]) == needle[k]) k++
        sinceAsked += k
        same = k == m
      }
      if (!same) {
        at++
        continue
      }
      if (hits.size >= limits.maxHits) return TextFound(hits, true)
      var lineEnd = text.indexOf('\n', at)
      if (lineEnd < 0) lineEnd = n
      var from = lineStart
      var to = lineEnd
      while (from < at && blank(text[from])) from++
      while (to > at + m && blank(text[to - 1])) to--
      if (to - from > shown) {
        // Cut around the match; a query longer than a row shows starts the row.
        val first = if (m >= shown) at else minOf(maxOf(at - (shown - m) / 2, from), to - shown)
        from = first
        to = first + shown
      }
      val row = CharArray(to - from) { text[from + it].let { ch -> if (ch.isISOControl()) ' ' else ch } }
      hits += TextHit(path, line, String(row), (at - from)..(minOf(at + m, to) - from - 1))
      if (++inFile >= limits.maxPerFile) break
      // One row for a line: on from the line's end.
      at = lineEnd
    }
  }
  return TextFound(hits, false)
}
