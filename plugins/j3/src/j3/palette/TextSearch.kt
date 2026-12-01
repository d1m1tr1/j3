package j3.palette

import j3.code.DiskReader
import j3.code.IndexLimits
import j3.code.safeRelative
import j3.code.sameRoot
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
data class TextFound(
  val hits: List<TextHit>, val stoppedEarly: Boolean,
  /** The folder is no longer the one that was attached: nothing of it was read. */
  val moved: Boolean = false,
)

private const val QUERY_MAX = 1_000
private const val PATH_MAX = 4_096
private const val READ_STEP = 65_536
private const val FILE_MAX = 16L * 1_048_576
private const val ZERO_LOOKED_AT = 8_192

/** A letter without its case, as far as one character goes. */
private fun folded(c: Char): Char = Character.toLowerCase(Character.toUpperCase(c))

private fun blank(c: Char): Boolean = c <= ' ' || c == '\u007f' || c.isWhitespace()

/**
 * The lines of the files [paths] (relative to [folder], read in the order given) that hold [query]: taken as it is
 * written, case aside, trimmed; under 3 characters, or with a line break in it, nothing is searched.
 *
 * A path is read only when it is a regular file inside the folder and nothing on the way to it is a link: it is
 * read by [DiskReader], which opens folder after folder from the folder's real path and follows no link, so a
 * link, a file behind a linked folder (though the link stays inside), a path with `..` in it, and a folder swapped
 * for a link while the search runs are all passed over. So are a file over [TextLimits.maxFileBytes] (never more
 * than 16 MiB, whatever the limit says) and one with a zero byte in its first 8 KiB. Text is read as UTF-8, bad
 * bytes replaced. A file gives at most [TextLimits.maxPerFile] hits, the first ones, one for a line; a row shows
 * at least one character.
 *
 * The search stops with `stoppedEarly` at [TextLimits.maxHits], [TextLimits.maxFiles], [TextLimits.maxTotalBytes]
 * or [TextLimits.maxMs] (by [nowMs]) when more was left to do. With [expected], a folder that is no longer the one
 * that was attached is not read, and the answer says it moved ([TextFound.moved]).
 * [goOn] is asked before each file, before each 64 KiB read of it, after the read, and after each 64 KiB compared; false ends the search with what was found and no word of stopping early. Never throws
 * for what a path or a file holds.
 */
fun searchText(
  folder: Path, paths: List<String>, query: String, limits: TextLimits = TextLimits(), nowMs: () -> Long, goOn: () -> Boolean,
  /** What the folder was when it was attached; null for the folder as it is now. */
  expected: j3.code.RootIdentity? = null,
): TextFound {
  if (askedOf(query) == null) return TextFound(emptyList(), false)
  // A folder that is not the one that was attached is not read at all: another folder at its path, or a link to it.
  if (expected != null && !sameRoot(folder, expected)) return TextFound(emptyList(), false, moved = true)
  val real = try {
    if (expected != null) folder else folder.toRealPath()
  }
  catch (_: IOException) {
    return TextFound(emptyList(), false)
  }
  catch (_: SecurityException) {
    return TextFound(emptyList(), false)
  }
  // The folder's own reader: it opens folder after folder from the root and passes through no link, so a folder
  // swapped for a link between a look and the read leads nowhere. It reads nothing over the size it is given, and
  // it holds the folder it opens to what was attached ([expected]).
  val reader = DiskReader(real, emptyList(), IndexLimits(maxFileBytes = maxOf(fileMaxOf(limits), 0)), expected = expected)
  val sizeOf = { path: String ->
    try {
      val facts = Files.readAttributes(real.resolve(path), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
      if (facts.isRegularFile) facts.size() else null
    }
    catch (_: IOException) {
      null
    }
    catch (_: InvalidPathException) {
      null
    }
    catch (_: SecurityException) {
      null
    }
  }
  // The read of one file is given up between two of its steps when the palette asks something else.
  val found = searchTextIn(paths, query, limits, nowMs, goOn, sizeOf) { reader.read(it, goOn) }
  // Replaced while it was searched: the reader gave up each file from then on, and the palette says why rows are missing.
  return if (expected != null && !sameRoot(folder, expected)) found.copy(moved = true) else found
}

/** How many bytes [text] takes as UTF-8. */
private fun utf8Bytes(text: String): Long {
  var bytes = 0L
  var i = 0
  val n = text.length
  while (i < n) {
    val c = text[i]
    if (c.code < 0x80) bytes += 1
    else if (c.code < 0x800) bytes += 2
    else if (c.isHighSurrogate() && i + 1 < n && text[i + 1].isLowSurrogate()) {
      bytes += 4
      i++
    }
    else bytes += 3
    i++
  }
  return bytes
}

/** The query as it is searched: trimmed; null for one under 3 characters, too long, or with a line break in it. */
private fun askedOf(query: String): String? {
  val asked = if (query.length > 4 * QUERY_MAX) "" else query.trim()
  return if (asked.length < 3 || asked.length > QUERY_MAX || asked.any { it == '\n' || it == '\r' }) null else asked
}

private fun fileMaxOf(limits: TextLimits): Long = minOf(limits.maxFileBytes, FILE_MAX)

/**
 * [searchText] over what [sizeOf] and [read] give for a path: the size in bytes of the regular file it names (null
 * for anything else), and its text when it could be read within the file limit (null otherwise).
 */
internal fun searchTextIn(paths: List<String>, query: String, limits: TextLimits, nowMs: () -> Long, goOn: () -> Boolean, sizeOf: (String) -> Long?, read: (String) -> String?): TextFound {
  val asked = askedOf(query) ?: return TextFound(emptyList(), false)
  val needle = CharArray(asked.length) { folded(asked[it]) }
  val hits = ArrayList<TextHit>()
  val began = nowMs()
  var files = 0
  var total = 0L
  val shown = maxOf(limits.maxLineChars, 1)
  val fileMax = fileMaxOf(limits)
  if (limits.maxPerFile <= 0 || fileMax < 0) return TextFound(hits, false)
  for (path in paths) {
    if (!goOn()) return TextFound(hits, false)
    if (nowMs() - began > limits.maxMs) return TextFound(hits, true)
    // A path as the listing writes it: no `..`, no `.`, nothing from the top.
    if (path.isEmpty() || path.length > PATH_MAX || !safeRelative(path)) continue
    val size = sizeOf(path) ?: continue
    if (size > fileMax) continue
    // Another file is there to read: at a limit, this is where the search says it stopped.
    if (files >= limits.maxFiles || total + size > limits.maxTotalBytes) return TextFound(hits, true)
    files++
    val text = read(path)
    // What was read counts, whether it is searched or not, and in bytes: a file can have grown since it was looked
    // at. Of a text, the bytes it is written in (never more than the reader reads of one file: a byte that was no
    // text became a character of three). Of a file the reader gave up: what was seen when it is still as it was
    // (the reader passes through no link and read nothing of it, or no more than that); all the reader takes of one
    // file when it changed or went meanwhile, since how much was taken is then not known.
    total += maxOf(size, if (text != null) minOf(utf8Bytes(text), fileMax) else if (sizeOf(path) == size) size else fileMax + 1)
    if (!goOn()) return TextFound(hits, false)
    if (text == null) continue
    var zero = false
    for (k in 0 until minOf(text.length, ZERO_LOOKED_AT)) if (text[k] == '\u0000') {
      zero = true
      break
    }
    if (zero) continue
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
      // Never half of a character that takes two places at an end of the row.
      if (row.isNotEmpty() && row[0].isLowSurrogate()) row[0] = ' '
      if (row.isNotEmpty() && row[row.size - 1].isHighSurrogate()) row[row.size - 1] = ' '
      hits += TextHit(path, line, String(row), (at - from)..(minOf(at + m, to) - from - 1))
      if (++inFile >= limits.maxPerFile) break
      // One row for a line: on from the line's end.
      at = lineEnd
    }
  }
  return TextFound(hits, false)
}
