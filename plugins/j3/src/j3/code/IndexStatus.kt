package j3.code

/** Where a root's index stands: not asked for, being read, or there. */
enum class IndexPhase { NONE, INDEXING, READY }

/**
 * What is shown of one root's index (board `IndexStatus`). While it is read, [done] of [total] files are through;
 * [first] says there is no earlier index to answer from meanwhile. Once there: the indexed files of each language
 * ([counts]: the languages the root has files of, see [languageCounts]), how many files were left out ([skipped]: too large, one long line,
 * generated, a link), and whether the root holds more files than the cap [maxFiles] ([capped]). [failed] says the
 * last reading ended in an error and what is shown is what was there before.
 */
data class IndexStatus(
  val root: String,
  val phase: IndexPhase,
  val first: Boolean = false,
  val done: Int = 0,
  val total: Int = 0,
  val counts: Map<Lang, Int> = emptyMap(),
  val skipped: Int = 0,
  val capped: Boolean = false,
  val maxFiles: Int = IndexLimits().maxFiles,
  val failed: Boolean = false,
)

/**
 * The indexed files of each language a root has files of, from the paths that are indexed and what was left out:
 * a language all of whose files were left out is there with none, one the root has no file of is not there at all.
 * A file of a vendored folder counts for nothing, as it is not the root's own.
 */
fun languageCounts(indexed: Iterable<String>, skipped: Map<String, Skip>): Map<Lang, Int> {
  val found = HashMap<Lang, Int>()
  for (path in indexed) langOf(path)?.let { found.merge(it, 1, Int::plus) }
  for ((path, why) in skipped) if (why != Skip.VENDORED) langOf(path)?.let { found.putIfAbsent(it, 0) }
  val counts = LinkedHashMap<Lang, Int>()
  for (lang in INDEXED_LANGUAGES) found[lang]?.let { counts[lang] = it }
  return counts
}

private fun nameOf(root: String): String = root.trimEnd('/').substringAfterLast('/')

/** The status bar while a root is read for the first time: `Indexing code · 4,210 of 6,800 files`. Null at any other time: once done, nothing is shown. */
fun indexingLine(status: IndexStatus): String? =
  if (status.phase != IndexPhase.INDEXING || !status.first) null
  else "Indexing code · ${grouped(minOf(status.done, status.total))} of ${grouped(status.total)} ${if (status.total == 1) "file" else "files"}"

/** The first line of the hover on the breadcrumb: `Code index · sintick-platform`. */
fun indexTitle(status: IndexStatus): String = "Code index · ${nameOf(status.root)}"

/** What the second line says of a root that holds no file of a language j3 indexes itself. */
const val NO_INDEXED_LANGUAGE: String = "No files of an indexed language"

/**
 * The second: `Go 1,912 · PHP 0 · TypeScript 3,104 · JavaScript 212` — the languages the root has files of
 * ([IndexStatus.counts] names them), in the status's order; one whose every file was left out stands with 0.
 */
fun indexCounts(status: IndexStatus): String =
  INDEXED_LANGUAGES.filter { it in status.counts }.joinToString(" · ") { "${langName(it)} ${grouped(status.counts.getValue(it))}" }.ifEmpty { NO_INDEXED_LANGUAGE }

/** The third: `2 files skipped · kept in memory, rebuilt after a restart`; without its first part when nothing was skipped. */
fun indexFooter(status: IndexStatus): String {
  val kept = "kept in memory, rebuilt after a restart"
  return when (status.skipped) {
    0 -> kept
    1 -> "1 file skipped · $kept"
    else -> "${grouped(status.skipped)} files skipped · $kept"
  }
}

/** The notice shown once per root when the cap was reached: `Only the first 50,000 files of monorepo are indexed for navigation`. */
fun capNoticeTitle(status: IndexStatus): String = "Only the first ${grouped(status.maxFiles)} files of ${nameOf(status.root)} are indexed for navigation"

const val CAP_NOTICE_BODY: String = "Names in the rest are not followed."

/** The quiet mark in the status bar after the notice: `Code index: first 50,000 files`; null when the root is not capped. */
fun capMark(status: IndexStatus): String? = if (status.capped && status.phase == IndexPhase.READY) "Code index: first ${grouped(status.maxFiles)} files" else null

private fun megabytes(bytes: Long): String {
  val whole = bytes / 1_000_000
  return if (whole >= 1 && bytes % 1_000_000 == 0L) "$whole MB" else if (bytes >= 1_000_000) "${bytes / 100_000 / 10.0} MB" else "${grouped((bytes / 1_000).toInt())} KB"
}

/**
 * What a file's own tab says when the file is not indexed: `This file is over 1 MB and is not indexed: names here
 * are not followed.` It promises no search by text: there is none for such a file. Null for a file of a vendored folder (it is read when a click leads into it) and for
 * a file of no indexed language.
 */
fun fileNotIndexedLine(skip: Skip, limits: IndexLimits = IndexLimits()): String? {
  val why = when (skip) {
    Skip.TOO_LARGE -> "is over ${megabytes(limits.maxFileBytes)}"
    Skip.LONG_LINE -> "has a line of over ${grouped(limits.maxLine)} characters"
    Skip.GENERATED -> "is generated"
    Skip.LINK -> "is a link"
    Skip.VENDORED, Skip.NOT_A_LANGUAGE -> return null
  }
  return "This file $why and is not indexed: names here are not followed."
}

/** The same for a file that could not be read. */
const val FILE_UNREADABLE_LINE: String = "This file cannot be read and is not indexed: names here are not followed."
