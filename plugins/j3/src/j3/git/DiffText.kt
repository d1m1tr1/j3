package j3.git

/*
 * A diff as text for an agent: cut to a size at the start of a file, and quoted line by line. The diff is what
 * git or `gh` printed of files written by anyone: it is read in one pass and never taken for anything but text.
 */

/** [text] within the size it was given, every line behind the prefix it was given; how many files were [left] out whole, and whether the last file shown is not whole ([inside]). */
data class CutDiff(val text: String, val left: Int, val inside: Boolean)

private const val FILE_START = "diff --git "
private const val NOTE_ROOM = 64
private const val BINARY_PATCH = "GIT binary patch"
private const val BINARY_NOTE = "[binary: left out]"

private fun lineBreak(c: Char): Boolean = c == '\n' || c == '\r' || c == ' ' || c == ' ' || c == '\u0085' || c == '\u000c' || c == '\u000b'

/**
 * [text] as a quote: every line starts with `> `, whatever ends a line in it (a form feed and Unicode's line ends
 * too), and other control characters are blanks. Nothing in it can stand at the start of a line.
 */
fun quoted(text: String, prefix: String = "> "): String {
  val out = StringBuilder(minOf(text.length.toLong() + text.length / 16 + prefix.length, 1L shl 20).toInt())
  out.append(prefix)
  var i = 0
  val n = text.length
  while (i < n) {
    val c = text[i]
    if (lineBreak(c)) {
      if (c == '\r' && i + 1 < n && text[i + 1] == '\n') i++
      out.append('\n').append(prefix)
    }
    else out.append(if (c.isISOControl()) ' ' else c)
    i++
  }
  return out.toString()
}

/**
 * [diff] in at most [maxChars] characters, each line behind [prefix]: whole files (each from its `diff --git`
 * line) while they fit, then `[cut: N more files]`. When not even the first file fits, its first lines and `[cut:
 * the rest of this file and N more files]`. Line ends are made `\n`, other control characters blanks, and the
 * bytes of a binary patch are left out. Empty for an empty diff or no room at all. One pass over at most what is
 * needed plus a count of the files that follow. With [lastPartial] the diff is the start of a longer one: its last
 * file may be incomplete, so that file is not shown unless it is the only one, and it counts as cut.
 */
fun diffWithin(diff: String, maxChars: Int, prefix: String = "", lastPartial: Boolean = false): CutDiff {
  val n = diff.length
  // In long numbers: a limit near the smallest number there is must not come out as room.
  val room = maxChars.toLong() - NOTE_ROOM - prefix.length
  if (n == 0 || maxChars <= 0 || room <= 0 || diff.isBlank()) return CutDiff("", 0, false)
  val out = StringBuilder(minOf(n.toLong() + n / 8, maxOf(maxChars, 16).toLong(), 1L shl 20).toInt())
  var files = 0
  var kept = 0
  var keptEnd = 0
  var full = false
  var binary = false
  var i = 0
  while (i < n) {
    var end = i
    while (end < n && !lineBreak(diff[end])) end++
    val start = diff.startsWith(FILE_START, i)
    if (start) {
      if (!full) {
        kept = files
        keptEnd = out.length
      }
      files++
      binary = false
    }
    // What is left out takes no room: the bytes of a binary patch.
    if (!full && !(binary && !start)) {
      val patch = diff.startsWith(BINARY_PATCH, i)
      val cost = prefix.length + (end - i) + 1 + if (patch) prefix.length + BINARY_NOTE.length + 1 else 0
      if (out.length + cost > room) full = true
      else {
        out.append(prefix)
        for (k in i until end) out.append(if (diff[k].isISOControl()) ' ' else diff[k])
        out.append('\n')
        if (patch) {
          binary = true
          out.append(prefix).append(BINARY_NOTE).append('\n')
        }
      }
    }
    i = if (end < n && diff[end] == '\r' && end + 1 < n && diff[end + 1] == '\n') end + 2 else end + 1
  }
  if (!full && !(lastPartial && files > 0)) return CutDiff(out.toString().trimEnd('\n'), 0, false)
  if (!full && kept == 0 && keptEnd == 0) {
    out.append(prefix).append("[cut: the rest of this file]")
    return CutDiff(out.toString(), 0, true)
  }
  // Text before the first `diff --git` line stays when it fits.
  if (kept > 0 || keptEnd > 0) {
    out.setLength(keptEnd)
    val left = files - kept
    out.append(prefix).append("[cut: ").append(left).append(" more files]")
    return CutDiff(out.toString(), left, false)
  }
  // Cut inside the first thing the diff holds: a file, or text before any file.
  val left = if (diff.startsWith(FILE_START)) maxOf(files - 1, 0) else files
  out.append(prefix).append(if (left > 0) "[cut: the rest of this file and $left more files]" else "[cut: the rest of this file]")
  return CutDiff(out.toString(), left, true)
}
