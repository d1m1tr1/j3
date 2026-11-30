package j3.code

import j3.repos.skippedByName

/**
 * The bounds of an index (ruling 5): files per root, bytes per file, characters per line, candidates shown.
 * Over a bound the file, or the rest of the root, is left out and said so; nothing is read past it.
 */
data class IndexLimits(val maxFiles: Int = 50_000, val maxFileBytes: Long = 1_000_000, val maxLine: Int = 5_000, val maxCandidates: Int = 50)

/** Why a file is not indexed. */
enum class Skip { TOO_LARGE, LONG_LINE, GENERATED, VENDORED, LINK, NOT_A_LANGUAGE }

/** A file as the listing of a root gives it: its path [relative] to the root, never read yet. [blob] is git's id of the tracked content. */
data class Listed(val relative: String, val size: Long, val modified: Long, val link: Boolean, val blob: String?)

/** What a file looked like when it was parsed; a file whose stamp is unchanged is not read again. */
data class FileStamp(val size: Long, val modified: Long, val blob: String?)

/**
 * What a refresh of a root has to do: [parse] these files (in the order of their paths), [drop] these from the index,
 * and what was left out and why ([skipped]; files that are no language at all are not named). [capped] says the
 * root holds more files than the cap and the rest was left out.
 */
data class IndexPlan(val parse: List<String>, val drop: List<String>, val skipped: Map<String, Skip>, val capped: Boolean)

/**
 * Why the file is not indexed, or null when it is. [head] is the beginning of the file's text (the whole text is as
 * good); it is looked at only when the cheaper reasons do not apply, so a caller may pass "" for a link or an
 * oversized file without reading it.
 */
fun skipReason(relative: String, size: Long, link: Boolean, head: String, limits: IndexLimits): Skip? = when {
  link -> Skip.LINK
  langOf(relative) == null -> Skip.NOT_A_LANGUAGE
  vendoredPath(relative) -> Skip.VENDORED
  size > limits.maxFileBytes -> Skip.TOO_LARGE
  longLine(head, limits.maxLine) -> Skip.LONG_LINE
  generatedByHead(head) -> Skip.GENERATED
  else -> null
}

/** The reasons that need no look into the file. */
private fun skipUnread(file: Listed, limits: IndexLimits): Skip? = when {
  file.link -> Skip.LINK
  langOf(file.relative) == null -> Skip.NOT_A_LANGUAGE
  vendoredPath(file.relative) -> Skip.VENDORED
  file.size > limits.maxFileBytes -> Skip.TOO_LARGE
  else -> null
}

/** Whether [text] has a line of more than [maxLine] characters: a minified bundle, not source. */
fun longLine(text: String, maxLine: Int): Boolean {
  var run = 0
  for (c in text) {
    if (c == '\n') run = 0
    else if (++run > maxLine) return true
  }
  return false
}

private val GENERATED_GO = Regex("""Code generated .* DO NOT EDIT""")
private val GENERATED_TAG = Regex("""@generated(?![A-Za-z0-9_])""")
private const val GENERATED_LINES = 20

/** Whether the first lines say the file is written by a tool: Go's `Code generated … DO NOT EDIT`, or an `@generated` tag. */
fun generatedByHead(head: String): Boolean {
  var from = 0
  repeat(GENERATED_LINES) {
    if (from >= head.length) return false
    var to = head.indexOf('\n', from)
    if (to < 0) to = head.length
    if (to - from <= HEAD_LINE_MAX) {
      val line = head.substring(from, to)
      if (GENERATED_GO.containsMatchIn(line) || GENERATED_TAG.containsMatchIn(line)) return true
    }
    from = to + 1
  }
  return false
}

private const val HEAD_LINE_MAX = 1_000

/** Whether the file lies in a folder of dependencies or build output: any folder on its path that the repository scan passes over. */
fun vendoredPath(relative: String): Boolean {
  var from = 0
  while (true) {
    val slash = relative.indexOf('/', from)
    if (slash < 0) return false
    if (slash > from && skippedByName(relative.substring(from, slash))) return true
    from = slash + 1
  }
}

/**
 * What a refresh has to do, given the root's [listed] files and the stamps of what the index already holds ([known]).
 * [heads] gives the beginning of a file and is asked only for files that are new or changed. The first
 * [IndexLimits.maxFiles] indexable files in the order of their paths are kept; the rest is left out and [IndexPlan.capped] set.
 */
fun indexPlan(listed: List<Listed>, known: Map<String, FileStamp>, heads: (String) -> String, limits: IndexLimits): IndexPlan =
  indexPlanReading(listed, known, { heads(it) }, limits, 0)

/**
 * As [indexPlan], for a caller that reads the disk: [heads] gives null for a file that cannot be read just now, which
 * then keeps its place if the index knows it and takes none if it does not, and is neither parsed nor dropped.
 * [reserved] places are held back for files the index keeps although this listing lacks them.
 */
fun indexPlanReading(listed: List<Listed>, known: Map<String, FileStamp>, heads: (String) -> String?, limits: IndexLimits, reserved: Int): IndexPlan {
  val parse = ArrayList<String>()
  val kept = HashSet<String>()
  val skipped = LinkedHashMap<String, Skip>()
  val room = limits.maxFiles - maxOf(0, reserved)
  var capped = false
  for (file in listed.sortedBy { it.relative }) {
    val unread = skipUnread(file, limits)
    if (unread != null) {
      if (unread != Skip.NOT_A_LANGUAGE) skipped[file.relative] = unread
      continue
    }
    if (kept.size + parse.size >= room) {
      capped = true
      break
    }
    if (known[file.relative] == FileStamp(file.size, file.modified, file.blob)) {
      kept += file.relative
      continue
    }
    val head = heads(file.relative)
    if (head == null) {
      if (file.relative in known) kept += file.relative
      continue
    }
    val reason = if (longLine(head, limits.maxLine)) Skip.LONG_LINE else if (generatedByHead(head)) Skip.GENERATED else null
    if (reason != null) skipped[file.relative] = reason else parse += file.relative
  }
  val parsing = parse.toHashSet()
  val drop = known.keys.filter { it !in kept && it !in parsing }.sorted()
  return IndexPlan(parse, drop, skipped, capped)
}

/** [listed] without what lies under one of the [nested] roots (a submodule, a repository inside a plain folder): those are indexed as their own roots. */
fun withoutNested(listed: List<String>, nested: List<String>): List<String> {
  if (nested.isEmpty()) return listed
  val prefixes = nested.map { it.trimEnd('/') + "/" }
  return listed.filter { path -> prefixes.none { path.startsWith(it) } }
}
