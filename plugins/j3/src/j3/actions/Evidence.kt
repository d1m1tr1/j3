package j3.actions

import java.util.Locale

/** What a command of `j3.json` is for, when the file says so: `"kind": "test"`. Only such a command gets a card of its result. */
enum class CommandKind(val id: String, val label: String) {
  TEST("test", "Test"), BUILD("build", "Build"), LINT("lint", "Lint");

  companion object {
    fun of(id: String): CommandKind? = entries.firstOrNull { it.id == id }
  }
}

/** A `summary` pattern longer than this is refused: nobody writes such a pattern to count a line. */
const val SUMMARY_MAX_CHARS = 300

/** How long a `summary` pattern may take on one line of output, and on all the lines of one output together. */
const val SUMMARY_LINE_MS = 100L
const val SUMMARY_TOTAL_MS = 1_000L

/** How much of an output is looked at for its counted line: its last lines, and of each line its start. */
const val SUMMARY_LINES = 400
const val SUMMARY_LINE_CHARS = 2_000

/**
 * Why [pattern] cannot be the `summary` of a command; null when it can. It is a regular expression of at most
 * [SUMMARY_MAX_CHARS] characters with one group (what passed) or two (what passed, what failed). The pattern is
 * the project's, which is to say anybody's: it is compiled here, and whatever that throws is a reason.
 */
fun summaryProblem(pattern: String): String? {
  if (pattern.length > SUMMARY_MAX_CHARS) return "it is longer than $SUMMARY_MAX_CHARS characters"
  val groups = try {
    java.util.regex.Pattern.compile(pattern).matcher("").groupCount()
  }
  catch (_: Exception) {
    return "it is no regular expression"
  }
  catch (_: StackOverflowError) {
    return "it is no regular expression"
  }
  if (groups != 1 && groups != 2) return "it needs one group for what passed, or two: what passed and what failed"
  // A counted repeat (`{n}`) runs its count whether or not it reads a letter, and no clock stops what reads none:
  // only a few small ones are taken, so that all of them nested still end at once.
  val repeats = COUNTED_REPEAT.findAll(pattern).toList()
  val counts = repeats.flatMap { found -> found.groupValues.drop(1).filter { it.isNotEmpty() } }
  if (repeats.size > SUMMARY_REPEATS || counts.any { it.length > 3 || it.toInt() > SUMMARY_REPEAT_MAX }) return "it repeats by a count more than $SUMMARY_REPEATS times, or more than $SUMMARY_REPEAT_MAX times at once"
  return null
}

/** How many counted repeats (`{n}`, `{n,m}`) a `summary` pattern may have, and the most each may count. */
const val SUMMARY_REPEATS = 3
const val SUMMARY_REPEAT_MAX = 100
private val COUNTED_REPEAT = Regex("\\{(\\d+)(?:,(\\d*))?\\}")

/** A command the project declared with its [kind]: the only commands j3 calls a test, a build or a lint run. */
data class ProjectCommand(val name: String, val command: String, val kind: CommandKind, val summary: String? = null)

/**
 * The declared command that [ran] is, when it is one: the command of a script of [scripts] that has a kind, the
 * same text after trimming, as a command is matched for what it needs. j3 does not guess: a command that only
 * looks like a test run is no declared one. The first script that names it so says its kind.
 */
fun declaredCommand(scripts: List<ProjectScript>, ran: String): ProjectCommand? {
  val asked = ran.trim()
  if (asked.isEmpty()) return null
  return scripts.firstOrNull { it.kind != null && it.command.trim() == asked }?.let { ProjectCommand(it.name, it.command.trim(), it.kind!!, it.summary) }
}

/** How a command stands: it runs, it ended, the agent said it failed, or it was stopped before it ended. */
enum class RunEnd { RUNNING, ENDED, FAILED, STOPPED }

/** What the card of a result is drawn in: amber while it runs, green for one that ended well, red for one that failed, grey for one that was stopped. */
enum class EvidenceState { RUNNING, ENDED, FAILED, STOPPED }

/**
 * What j3 saw of a declared command: its [kind] and [command], how it [state]s, the [result] in words
 * (`2,639 passing · 0 failing`, `exit 0`, `running`, `stopped`), the numbers of the counted line when the project
 * gave a pattern and a line matched ([counted]), the [exit] code when the agent said one, and how long it took
 * ([tookMs], negative when not known).
 */
data class Evidence(
  val kind: CommandKind, val command: String, val state: EvidenceState, val result: String,
  val passing: Int? = null, val failing: Int? = null, val exit: Int? = null, val tookMs: Long = -1, val counted: Boolean = false,
) {
  /** The line under the result, as the board draws it; null for a result that is the exit code and the time alone. */
  val note: String? get() = when {
    !counted || state == EvidenceState.RUNNING || state == EvidenceState.STOPPED -> null
    state == EvidenceState.FAILED -> listOfNotNull(exit?.let { "exit $it" }, "the agent's own words stay as they are; j3 marks nothing in them").joinToString(" · ")
    else -> listOfNotNull(exit?.let { "exit $it" }, "counted by the project's pattern for ${kind.id}").joinToString(" · ")
  }
}

/** The numbers of a counted line: what passed, and what failed when the pattern has a group for it. */
data class Counted(val passing: Int, val failing: Int?)

/** A text that says no when it is read after its time is over: the only way to end a pattern that does not end. */
private class Timed(private val text: CharSequence, private val deadlineNanos: Long, private val clock: () -> Long) : CharSequence {
  private var reads = 0
  override val length: Int get() = text.length
  override fun get(index: Int): Char {
    if (++reads and 0xff == 0 && clock() > deadlineNanos) throw TookTooLong()
    return text[index]
  }

  override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = Timed(text.subSequence(startIndex, endIndex), deadlineNanos, clock)
  override fun toString(): String = text.toString()
}

private class TookTooLong : RuntimeException() {
  override fun fillInStackTrace(): Throwable = this
}

private fun number(group: String?): Int? {
  val digits = group?.filter { it in '0'..'9' } ?: return null
  return if (digits.isEmpty() || digits.length > 9) null else digits.toInt()
}

/**
 * The numbers of the last of [lines] that [pattern] matches; null when none does, when the pattern is no pattern
 * ([summaryProblem]), or when it took too long. Only the last [SUMMARY_LINES] lines are looked at, and none longer
 * than [SUMMARY_LINE_CHARS] characters, each for [lineMs] at most and all of them together for [totalMs]: a
 * pattern that does not end on a line counts nothing, and neither does one that throws. Nothing is thrown from
 * here. It can take up to [totalMs]: not for the UI thread.
 */
fun countedLine(pattern: String, lines: Sequence<String>, lineMs: Long = SUMMARY_LINE_MS, totalMs: Long = SUMMARY_TOTAL_MS, clock: () -> Long = System::nanoTime): Counted? {
  if (summaryProblem(pattern) != null) return null
  val compiled = try { java.util.regex.Pattern.compile(pattern) } catch (_: Exception) { return null } catch (_: StackOverflowError) { return null }
  val last = ArrayDeque<String>()
  for (line in lines) {
    if (last.size == SUMMARY_LINES) last.removeFirst()
    last.addLast(line)
  }
  val end = clock() + totalMs * 1_000_000
  for (line in last.asReversed()) {
    val now = clock()
    if (now > end) return null
    // A line too long to be looked at whole is not looked at: a piece of it could count what the line does not say.
    if (line.length > SUMMARY_LINE_CHARS) continue
    try {
      val lineEnd = minOf(end, now + lineMs * 1_000_000)
      val matcher = compiled.matcher(Timed(line, lineEnd, clock))
      if (!matcher.find()) continue
      // A match that came after its time is no count either.
      if (clock() > lineEnd) continue
      val passing = number(matcher.group(1)) ?: continue
      if (matcher.groupCount() < 2) return Counted(passing, null)
      return Counted(passing, number(matcher.group(2)) ?: continue)
    }
    catch (_: TookTooLong) {
      // This line is not counted; an earlier one may still be, within the time that is left.
      continue
    }
    catch (_: StackOverflowError) {
      return null
    }
    catch (_: RuntimeException) {
      return null
    }
  }
  return null
}

private fun grouped(count: Int): String = String.format(Locale.US, "%,d", count)

/**
 * What j3 saw of the declared [command]: it ended with [exit] (null when the agent said no code, and while it
 * runs), wrote [lines], and took [tookMs]. [end] says how it stands; without it a command with no exit code runs.
 * The result is the numbers of the last line the project's pattern matches, else the exit code. It failed when the
 * exit code is not 0, when the counted line says something failed, or when the agent said it failed. j3 counts and
 * reports: it judges nothing the agent says. Matching can take a second: not for the UI thread.
 */
fun evidence(command: ProjectCommand, exit: Int?, lines: Sequence<String>, tookMs: Long, end: RunEnd = if (exit == null) RunEnd.RUNNING else RunEnd.ENDED): Evidence =
  evidenceOf(command, exit, tookMs, end, if (end == RunEnd.RUNNING || end == RunEnd.STOPPED) null else command.summary?.let { countedLine(it, lines) })

/** [evidence] for a line that is already counted, or was not ([counted] is null). */
fun evidenceOf(command: ProjectCommand, exit: Int?, tookMs: Long, end: RunEnd, counted: Counted?): Evidence {
  val state = when {
    end == RunEnd.RUNNING -> EvidenceState.RUNNING
    end == RunEnd.STOPPED -> EvidenceState.STOPPED
    end == RunEnd.FAILED || (exit != null && exit != 0) || (counted?.failing ?: 0) > 0 -> EvidenceState.FAILED
    else -> EvidenceState.ENDED
  }
  val result = when {
    state == EvidenceState.RUNNING -> "running"
    state == EvidenceState.STOPPED -> "stopped"
    counted != null -> listOfNotNull("${grouped(counted.passing)} passing", counted.failing?.let { "${grouped(it)} failing" }).joinToString(" · ")
    exit != null -> "exit $exit"
    state == EvidenceState.FAILED -> "failed"
    else -> "ended"
  }
  val shown = counted?.takeIf { state == EvidenceState.ENDED || state == EvidenceState.FAILED }
  return Evidence(command.kind, command.command, state, result, shown?.passing, shown?.failing, exit, tookMs, counted = shown != null)
}

/** `0:42`, `1:02:03`: a clock. */
private fun asClock(seconds: Long): String {
  val tail = "%02d".format(seconds % 60)
  return if (seconds < 3600) "${seconds / 60}:$tail" else "${seconds / 3600}:${"%02d".format(seconds % 3600 / 60)}:$tail"
}

/** `38s`, `9m 41s`, `1h 05m`: how long something took. */
private fun asSpan(seconds: Long): String = when {
  seconds < 60 -> "${seconds}s"
  seconds < 3600 -> "${seconds / 60}m ${"%02d".format(seconds % 60)}s"
  else -> "${seconds / 3600}h ${"%02d".format(seconds % 3600 / 60)}m"
}

/** How long a command took, on its card: `9m 41s`, `24m 03s`, `38s`; a running or a stopped one as a clock, `0:42`. Empty when not known. */
fun evidenceTime(evidence: Evidence): String {
  if (evidence.tookMs < 0) return ""
  val seconds = evidence.tookMs / 1000
  return if (evidence.state == EvidenceState.RUNNING || evidence.state == EvidenceState.STOPPED) asClock(seconds) else asSpan(seconds)
}

/**
 * The last result of one kind in a thread, as a row of Details › Now: `Test` `2,639 passing` `· 9m 41s · turn 4`.
 * A kind the project declares and the thread never ran says so ([evidence] is null).
 */
data class EvidenceRow(val kind: CommandKind, val evidence: Evidence?, val turn: Int) {
  /** The result as the row says it: of a counted line the first number alone while nothing failed. */
  val result: String get() = when {
    evidence == null -> "not run in this thread"
    evidence.counted && evidence.failing.let { it == null || it == 0 } -> "${grouped(evidence.passing ?: 0)} passing"
    else -> evidence.result
  }

  /** What follows the result, dim: the time and the turn. */
  val dim: String get() = if (evidence == null) "" else listOfNotNull(rowTime(evidence).takeIf { it.isNotEmpty() }, "turn $turn").joinToString(" · ")
}

/** How long a command took, in a row: `9m 41s` under ten minutes, `24m` from there on. */
private fun rowTime(evidence: Evidence): String {
  if (evidence.tookMs < 0) return ""
  val seconds = evidence.tookMs / 1000
  return when {
    seconds < 600 -> asSpan(seconds)
    seconds < 3600 -> "${seconds / 60}m"
    else -> "${seconds / 3600}h ${seconds % 3600 / 60}m"
  }
}

/** The kinds [scripts] declare, in the order of [CommandKind]. */
fun declaredKinds(scripts: List<ProjectScript>): List<CommandKind> = CommandKind.entries.filter { kind -> scripts.any { it.kind == kind } }
