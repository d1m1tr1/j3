package j3.ui.right

/*
 * What a list of files shows before its first read ends, and after it (board `FilesStates`), the pure parts.
 */

/** How long a read runs before its state is drawn: a quick read never flashes it. */
const val READING_SHOWN_AFTER_MS: Long = 150

const val TRY_AGAIN: String = "Try again"

/** What is being read, with the words said while it runs. */
enum class Reading(val words: String) { CHANGES("Reading changes…"), FILES("Reading files…"), SINCE_START("Reading changes since the thread started…") }

/** What a list shows. */
sealed interface ListShown {
  /** The read runs, for less than [READING_SHOWN_AFTER_MS]: nothing new is drawn. */
  data object Waiting : ListShown

  /** The read runs: a turning mark, its [words], and [shapes] still row shapes. */
  data class Reading(val words: String, val shapes: Int) : ListShown

  /** The rows. */
  data object Rows : ListShown

  /** The read ended with nothing to list: [words]. */
  data class Empty(val words: String) : ListShown

  /** The read failed for [reason]: said in amber, with Try again. */
  data class Failed(val reason: String) : ListShown
}

/** How many still row shapes stand under the words while a read runs. */
const val READING_SHAPES: Int = 3

/**
 * What a list shows: while its first read runs ([readEnded] false), nothing until it ran [READING_SHOWN_AFTER_MS]
 * ([waitedMs]), then [reading]'s words and the row shapes. Once read: the reason of a [problem], else the rows,
 * else that the [project] has no changes.
 */
fun listShown(readEnded: Boolean, waitedMs: Long, rows: Int, problem: String?, reading: Reading, project: String): ListShown = when {
  !readEnded -> if (waitedMs < READING_SHOWN_AFTER_MS) ListShown.Waiting else ListShown.Reading(reading.words, READING_SHAPES)
  problem != null -> ListShown.Failed(j3.git.lineOf(problem.take(2_000), 300))
  rows > 0 -> ListShown.Rows
  else -> ListShown.Empty(noChangesIn(project))
}

/** The words of a list that was read and has nothing: `No changes in j3.` */
fun noChangesIn(project: String): String = "No changes in " + j3.git.lineOf(project.take(400), 80) + "."

/** The count beside a word: «…» until the first read ends, never a 0 that is not known yet. */
fun countShown(count: Int?, readEnded: Boolean): String? = if (!readEnded) "…" else count?.toString()

/** Whether the turning mark stands in the header: a refresh after the first read, which keeps the rows it has. */
fun headerTurns(readEnded: Boolean, busy: Boolean): Boolean = readEnded && busy
