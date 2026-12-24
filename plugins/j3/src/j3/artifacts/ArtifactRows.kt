package j3.artifacts

import j3.git.lineOf
import java.util.Locale

/*
 * The Artifacts window, the pure part: its rows from what j3 already knows of each thread — its notes, the
 * documents and plans it wrote, the results of its tests and builds, its checks. Nothing is copied or stored
 * anew: a row points at the file, the card or the notes where they are. Titles, paths and commands are a
 * thread's own text: each is shown on one line and cut.
 */

/** The kinds, each with the word of its filter chip, in the chips' order. */
enum class ArtifactKind(val chip: String) { PAGE("Pages"), DOCUMENT("Documents"), PICTURE("Pictures"), PLAN("Plans"), RESULT("Results"), NOTES("Notes") }

/** A thread's notes: how many decisions they hold, how many are open, and the turn they were last written in (0: not known). */
data class NotesFacts(val decisions: Int, val open: Int, val turn: Int)

/** A document or a saved plan: the file's [path] in the thread's folder, its [title], the [turn] that wrote it, for a plan whether it was [approved], and whether the file has since been [removed]. */
data class FileFacts(
  val path: String, val title: String, val turn: Int, val approved: Boolean? = null, val removed: Boolean = false,
  val changedDuringTurn: Boolean = false, val subagent: Boolean = false,
)

/** The result of a test or build run: the counts, the [command], the turn, and how long it took in [seconds] (null: not known); for a result that was not counted its own [words] (`exit 0`); the [mark] of its kind (`Test`, `Build`, `Lint`). */
data class TestFacts(val passing: Int, val failing: Int, val command: String, val turn: Int, val seconds: Long?, val words: String? = null, val mark: String = "Test")

/** A check of the thread's work: who checked ([by], an agent's name) and how many findings it gave. */
data class CheckFacts(val by: String, /** Null when they could not be counted: then no number is said. */ val findings: Int?, val turn: Int)

/** What the window needs to know of one thread. */
data class ArtifactFacts(
  val threadId: String, val threadTitle: String, val notes: NotesFacts? = null, val documents: List<FileFacts> = emptyList(), val plans: List<FileFacts> = emptyList(),
  val tests: List<TestFacts> = emptyList(), val checks: List<CheckFacts> = emptyList(),
  /** The folder the thread worked in when these facts were read; null when that is not said. */
  val folder: String? = null,
  /** The pages its agent linked to ([artifactPages]), and how many more links were left out. */
  val pages: List<PageFacts> = emptyList(), val moreLinks: Int = 0,
  /** Whether there were more than [moreLinks] links still. */
  val moreAtLeast: Boolean = false,
  /** The pictures inside its folder ([picturesOf]). */
  val pictures: List<FileFacts> = emptyList(),
  /** Overflow counts from turns that changed more than [TURN_ARTIFACTS_MAX] documents/pictures (#100). */
  val overflowTurns: List<Pair<Int, Int>> = emptyList(),
)

/**
 * One row: its [mark] (`Notes`, `Plan`, `Doc`, `Test`, `Check`), [title], the dim [detail] under it and the [tail]
 * at its right (`turn 2 · approved`); the [fact] at its right edge (`no findings`, `1m 12s`, `removed`); for a check its [findings]
 * and [check]; the thread it is of (named on the row where the window shows more than one);
 * the file's [path] where it is a file; [dim] for a file that was removed.
 */
data class ArtifactRow(
  val id: String, val kind: ArtifactKind, val mark: String, val title: String, val detail: String, val tail: String, val threadId: String, val threadTitle: String, val turn: Int, val path: String?, val dim: Boolean,
  val folder: String? = null,
  /** The address of a page; null for any other row. */
  val link: String? = null,
  /** The words at the right edge: what a check found, how long a test took, what the notes hold. A removed file has `removed`. */
  val fact: String = "",
  /** What a check found; null when it was not counted, or when the row is no check. */
  val findings: Int? = null,
  /** Whether the row is a check. */
  val check: Boolean = false,
)

/** A filter chip: `All 9`, `Documents 3`. [kind] null is all. */
data class ArtifactChip(val kind: ArtifactKind?, val label: String, val count: Int)

const val ARTIFACT_ROWS_MAX: Int = 5_000
const val ARTIFACTS_EMPTY: String = "Nothing yet. Documents, plans, test and build results and checks of this thread appear here."
private const val PER_THREAD = 500
private const val SHOWN = 300

private fun line(text: String, max: Int = SHOWN): String = lineOf(text.take(4 * max), max)

private fun grouped(count: Int): String = String.format(Locale.US, "%,d", maxOf(count, 0))

private fun turn(turn: Int, more: String? = null): String = listOfNotNull(if (turn > 0) "turn ${grouped(turn)}" else null, more).joinToString(" · ")

private fun took(seconds: Long?): String? {
  if (seconds == null || seconds < 0) return null
  val s = minOf(seconds, 360_000L)
  return if (s < 60) "${s}s" else if (s < 3_600) "${s / 60}m ${s % 60}s" else "${s / 3_600}h ${s % 3_600 / 60}m"
}

/** The tail of a file row: the name of the folder the file is in. Slashes at the end of [path] are dropped first, as [shownFileName] drops them. */
private fun tailOf(path: String): String = line(path.trimEnd('/').substringBeforeLast('/', "").substringAfterLast('/'))

/** The file name of a [path] ([shownFileName]), cut to one line. */
private fun nameOf(path: String): String = line(shownFileName(path))

/**
 * The name of a file that has no title. It is the last part of [path], after the slashes at its end are dropped.
 * With no such part it is the path, trimmed. An empty path is `Untitled`. Actions keep the path as given.
 */
fun shownFileName(path: String): String = path.trimEnd('/').substringAfterLast('/').ifBlank { path.trim() }.ifEmpty { "Untitled" }

/** Whether the row is drawn quiet: a file that was removed, and a check with no findings. */
fun ArtifactRow.quiet(): Boolean = dim || (check && findings == 0)

/** The fact of a pinned row and of a row of Details › Artifacts: its turn ([ArtifactRow.tail]), or `removed` for a file that was removed. */
fun ArtifactRow.turnFact(): String = if (dim) fact else tail

private fun plural(count: Int, one: String): String = "${grouped(count)} $one${if (count == 1) "" else "s"}"

/**
 * The rows of [threads], thread by thread in the order given, and in a thread: its notes, its plans, its documents,
 * its test and build results, its checks. A file that was removed stays as a dim row whose fact is `removed`. Notes
 * that hold nothing give no row. At most 500 documents, plans, test results and checks each for a thread, and 5,000 rows in all.
 */
fun artifactsOf(threads: List<ArtifactFacts>): List<ArtifactRow> {
  val out = ArrayList<ArtifactRow>()
  for (thread in threads) {
    if (out.size >= ARTIFACT_ROWS_MAX) break
    // The thread's id and a file's path are kept as they are: actions go by them. What is shown is on one line.
    val id = thread.threadId
    val name = line(thread.threadTitle, 120)
    fun add(key: String, kind: ArtifactKind, mark: String, title: String, detail: String, tail: String, turn: Int, path: String?, dim: Boolean, link: String? = null, fact: String = "", findings: Int? = null, check: Boolean = false) {
      if (out.size < ARTIFACT_ROWS_MAX) out += ArtifactRow("$id:$key", kind, mark, title, detail, tail, id, name, maxOf(turn, 0), path, dim, thread.folder, link, fact, findings, check)
    }
    thread.notes?.takeIf { it.decisions > 0 || it.open > 0 }?.let {
      val decisions = if (it.decisions > 0) "${plural(it.decisions, "decision")} · " else ""
      add("notes", ArtifactKind.NOTES, "Notes", "Notes of this thread", "", turn(it.turn), it.turn, null, false,
          fact = "$decisions${grouped(it.open)} open")
    }
    fun file(file: FileFacts, kind: ArtifactKind, key: String, mark: String) {
      // A file that was removed says so as its fact: the fact is never cut.
      val removed = if (file.removed) "removed" else ""
      val tag = when {
        file.approved == true -> "approved"
        file.subagent -> "subagent"
        file.changedDuringTurn -> "changed during this turn"
        else -> null
      }
      // A file with a title goes by it, with no tail; one with none goes by its file name, its folder as the tail.
      if (file.title.isBlank() || file.title.trim() == file.path.trim()) {
        add("$key:${file.path}", kind, mark, nameOf(file.path), tailOf(file.path), turn(file.turn, tag), file.turn, file.path, file.removed, fact = removed)
        return
      }
      add("$key:${file.path}", kind, mark, line(file.title), "", turn(file.turn, tag), file.turn, file.path, file.removed, fact = removed)
    }
    // A file written in several turns is one row, with its latest turn, where it first stood.
    fun once(files: List<FileFacts>): Collection<FileFacts> {
      val byPath = LinkedHashMap<String, FileFacts>()
      for (fact in files.take(PER_THREAD)) {
        val known = byPath[fact.path]
        if (known == null || fact.turn >= known.turn) byPath[fact.path] = fact
      }
      return byPath.values
    }
    for (plan in once(thread.plans)) file(plan, ArtifactKind.PLAN, "plan", "Plan")
    for (document in once(thread.documents)) file(document, ArtifactKind.DOCUMENT, "doc", "Doc")
    // A page goes by the words of its link, else by its address; under it, its host.
    for (page in thread.pages.take(PAGE_LINKS_MAX)) {
      val host = page.url.substringAfter("://").substringBefore('/')
      add("page:${page.url}", ArtifactKind.PAGE, "Page", line(page.title ?: "").ifEmpty { line(page.url.substringAfter("://")) }, host, turn(page.turn), page.turn, null, false, page.url)
    }
    // A picture goes by its path; one that is gone says so as its fact, dim.
    for (picture in once(thread.pictures)) {
      val picTag = when {
        picture.subagent -> "subagent"
        picture.changedDuringTurn -> "changed during this turn"
        else -> null
      }
      add("picture:${picture.path}", ArtifactKind.PICTURE, "Picture", nameOf(picture.path), tailOf(picture.path), turn(picture.turn, picTag), picture.turn, picture.path, picture.removed, fact = if (picture.removed) "removed" else "")
    }
    for ((overflowTurn, count) in thread.overflowTurns) {
      add("overflow:$overflowTurn", ArtifactKind.DOCUMENT, "Doc",
          "More than $TURN_ARTIFACTS_MAX documents and pictures changed in turn ${grouped(overflowTurn)} (${grouped(count)} total). Not listed.",
          "", turn(overflowTurn), overflowTurn, null, dim = true)
    }
    for ((k, test) in thread.tests.take(PER_THREAD).withIndex()) {
      val words = test.words?.let { line(it, 120) }?.takeIf { it.isNotEmpty() } ?: "${grouped(test.passing)} passing · ${grouped(test.failing)} failing"
      add("test:${maxOf(test.turn, 0)}:$k", ArtifactKind.RESULT, line(test.mark, 12).ifEmpty { "Test" }, words, line(test.command), turn(test.turn), test.turn, null, false, fact = took(test.seconds) ?: "")
    }
    for ((k, check) in thread.checks.take(PER_THREAD).withIndex()) {
      val by = line(check.by, 60).let { if (it.isEmpty()) "Check" else "$it check" }
      // Not counted is not none: the row says who checked, and nothing of how much was found.
      val fact = when (val count = check.findings) {
        null -> ""
        else -> if (count > 0) plural(count, "finding") else "no findings"
      }
      add("check:${maxOf(check.turn, 0)}:$k", ArtifactKind.RESULT, "Check", by, "", turn(check.turn), check.turn, null, false, fact = fact, findings = check.findings, check = true)
    }
  }
  return out
}

/** The chips over the rows: `All 9`, then every kind that has a row, with its count. A kind with no row has no chip. */
fun artifactChips(rows: List<ArtifactRow>): List<ArtifactChip> {
  val counts = IntArray(ArtifactKind.entries.size)
  for (row in rows) counts[row.kind.ordinal]++
  return listOf(ArtifactChip(null, "All", rows.size)) + ArtifactKind.entries.filter { counts[it.ordinal] > 0 }.map { ArtifactChip(it, it.chip, counts[it.ordinal]) }
}

/** The [chips] as the tabs over the rows: each word with its count beside it. */
fun artifactTabs(chips: List<ArtifactChip>): List<j3.ui.TabWord> = chips.map { j3.ui.TabWord(it.label, it.count) }

/** The rows a chip leaves; all of them for `All` (null). */
fun shownArtifacts(rows: List<ArtifactRow>, kind: ArtifactKind?): List<ArtifactRow> = if (kind == null) rows else rows.filter { it.kind == kind }

/**
 * A row's menu. A page's and a picture's as board `ArtifactsMore` draws it: Open, Open the thread, Pin or Unpin
 * ([pinned]), Copy link (a picture: Copy Path). The others keep theirs, with Pin or Unpin. What was removed is not
 * opened; only a plan or a document has a source to open and only a file a path to copy.
 */
fun artifactActions(row: ArtifactRow, pinned: Boolean = false): List<String> {
  val pin = if (pinned) "Unpin" else "Pin"
  return when (row.kind) {
    ArtifactKind.PAGE -> listOf("Open", "Open the thread", pin, "Copy link")
    ArtifactKind.PICTURE -> listOfNotNull("Open".takeIf { !row.dim }, "Open the thread", pin, "Copy Path".takeIf { row.path != null })
    else -> listOfNotNull(
      "Open".takeIf { !row.dim },
      "Open Source".takeIf { !row.dim && row.path != null && (row.kind == ArtifactKind.PLAN || row.kind == ArtifactKind.DOCUMENT) },
      "Show in Thread", pin, "Send to thread…", "Ask another thread…",
      "Copy Path".takeIf { row.path != null },
    )
  }
}
