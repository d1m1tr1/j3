package j3.dev

import j3.agents.ModelChoice
import j3.threads.VisitMessage

/** What the screen of an agent's own program waits for, as `visit-real` reads it. */
internal sealed interface VisitScreen {
  /** Nothing that it knows. */
  data object Unknown : VisitScreen

  /** The box for a message, with what stands in it. */
  data class Input(val text: String) : VisitScreen

  /** A list to pick from: the [marked] option is the one that Enter takes. [target] is the one to take; null: nobody said what to answer. */
  data class Menu(val options: List<String>, val marked: Int, val target: Int?) : VisitScreen
}

/** How many of the last lines count as the screen: what is above them was drawn earlier. */
private const val SCREEN_LINES = 40

private val MARK = Regex("^\\s*[❯›>](\\s+(.*))?$")
private val NUMBERED = Regex("^\\s*(?:[❯›>]\\s*)?\\d+\\.\\s+(.*)$")
private val YES_OR_NO = Regex("^(Yes|No)\\b.*")
/** The option that says what is asked when the question went off a low screen. */
private val TRUSTS = Regex("^Yes, I trust this (folder|directory)$")
private val FRAME = Regex("[│┃╭╮╰╯─━]")

/** The lines of [text] without empty ones, frames and hard spaces. */
private fun linesOf(text: String): List<String> = text.lines().map { it.replace('\u00A0', ' ').replace(FRAME, " ").trimEnd() }.filter { it.isNotBlank() }

/** What stands in [line] behind its mark; null for a line with none. */
private fun marked(line: String): String? = MARK.matchEntire(line)?.let { it.groupValues[2].trim() }

/**
 * What the screen [text] waits for. The last line with a mark decides: it is an option when it has a number, or says yes or no
 * beside a line that says the other; else it is the box. A question about trust gets yes, and an offered update is skipped. No other question has an answer.
 */
internal fun readVisitScreen(text: String): VisitScreen {
  val lines = linesOf(text).takeLast(SCREEN_LINES)
  val at = lines.indexOfLast { marked(it) != null }
  // Codex draws its box before it has the conversation: what is typed then can get lost.
  if (at < 0 || lines.any { it.trim().startsWith("Resuming session") }) return VisitScreen.Unknown
  val here = marked(lines[at]).orEmpty()
  val isOption: (String) -> String? = when {
    NUMBERED.matches(lines[at]) -> { line -> NUMBERED.matchEntire(line)?.groupValues?.get(1)?.trim() }
    YES_OR_NO.matches(here) -> { line -> (marked(line) ?: line.trim()).takeIf(YES_OR_NO::matches) }
    else -> return VisitScreen.Input(here)
  }
  val first = (at downTo 0).takeWhile { isOption(lines[it]) != null }.last()
  val options = (first until lines.size).asSequence().map { isOption(lines[it]) }.takeWhile { it != null }.filterNotNull().toList()
  if (options.size < 2) return VisitScreen.Input(here)
  val asked = lines.subList((first - 12).coerceAtLeast(0), first).joinToString(" ")
  val target = when {
    asked.contains("trust", ignoreCase = true) || options.any(TRUSTS::matches) -> options.indexOfFirst { it.startsWith("Yes") }.takeIf { it >= 0 } ?: options.indexOf("Trust and continue")
    asked.contains("update", ignoreCase = true) || options.any { it.startsWith("Update now") } -> options.indexOfFirst { it == "Skip" }
    else -> -1
  }
  return VisitScreen.Menu(options, at - first, target.takeIf { it >= 0 })
}

private fun squashed(lines: List<String>): String = lines.joinToString("") { line -> line.filterNot(Char::isWhitespace) }

/** Whether the line [at] of [lines] has a mark with all of [text] behind it, also over several lines. */
private fun holds(lines: List<String>, at: Int, text: String): Boolean = squashed(lines.drop(at)).drop(1).startsWith(squashed(listOf(text)))

/** Whether the box of [screen] holds all of [text], also over several lines. The list of commands that a `/` opens can have a mark of its own under the box. */
internal fun visitTyped(screen: String, text: String): Boolean {
  val lines = linesOf(screen)
  val marks = lines.indices.filter { marked(lines[it]) != null }
  val box = marks.lastOrNull() ?: return false
  if (holds(lines, box, text)) return true
  val above = marks.dropLast(1).lastOrNull() ?: return false
  return text.startsWith("/") && marked(lines[box]).orEmpty().startsWith("/") && marked(lines[above]) == text
}

private val OK_SAID = Regex("^\\s*[⏺●•]\\s*ok\\.?$", RegexOption.IGNORE_CASE)

private fun <T> List<T>.endsWith(end: List<T>): Boolean = size >= end.size && subList(size - end.size, size) == end

/**
 * Whether [screen] has an `ok` that answers the [message], sent last. [before] is the screen as it was before the Enter.
 * Where the message is on the screen, the answer is a line after it. A program that draws on a screen of its own keeps nothing
 * of what went off it: there the answer is an `ok` that has other lines over it than each `ok` of [before] had.
 */
internal fun visitAnswered(screen: String, message: String, before: String): Boolean {
  val lines = linesOf(screen)
  val marks = lines.indices.filter { marked(lines[it]) != null }
  val box = marks.lastOrNull() ?: return false
  if (holds(lines, box, message)) return false
  val sent = marks.dropLast(1).lastOrNull { holds(lines, it, message) }
  if (sent != null) {
    val length = 1 + squashed(listOf(message)).length
    var read = 0
    val rest = lines.subList(sent, box).dropWhile { line -> (read < length).also { read += squashed(listOf(line)).length } }
    return rest.any { line -> line.filter(Char::isLetter).equals("ok", ignoreCase = true) }
  }
  fun over(all: List<String>): List<List<String>> = all.indices.filter { OK_SAID.matches(all[it]) }.map { at -> all.take(at).map(String::trim) }
  val old = over(linesOf(before))
  // One that only moved up lost some of the lines over it, and the others are the same.
  return over(lines.take(box)).any { now -> now.isNotEmpty() && old.none { it.endsWith(now) || now.endsWith(it) } }
}

/** The model whose name says that it is a small one; null when none is offered: the agent's own choice stays. */
internal fun cheapestModel(models: List<ModelChoice>): String? =
  listOf("haiku", "nano", "mini").firstNotNullOfOrNull { small ->
    models.firstOrNull { model -> listOf(model.id, model.label).any { Regex("(^|[^a-z])$small([^a-z]|$)").containsMatchIn(it.lowercase()) } }?.id
  }

internal fun lowestEffort(efforts: List<ModelChoice>): String? =
  listOf("minimal", "low").firstNotNullOfOrNull { low -> efforts.firstOrNull { it.id.equals(low, true) || it.label.equals(low, true) }?.id }

private val ADDRESS = Regex("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+")

/** The end of the screen [text] in one line, for the log: with no address of an account. */
internal fun screenForLog(text: String): String = linesOf(text).takeLast(18).joinToString(" ⏎ ") { it.trim() }.replace(ADDRESS, "<address>").takeLast(1_500)

/**
 * The agents of a real run of `visit-real`, and the ways of the stand-in: it answers, it never answers in the terminal, it ends at once.
 * The last three leave a thread for `visit-real-finish`: the run stops after the answer in the terminal, or it leaves the program
 * there, for an app that is stopped then, or it stops at the question about the folder, in a program that looks like Codex.
 */
internal val VISIT_REAL_AGENTS = listOf("claude", "codex")
internal val VISIT_CUT_WAYS = listOf("stops", "leaves", "asks")
internal val VISIT_STAND_IN_WAYS = listOf("answers", "silent", "ends") + VISIT_CUT_WAYS

/** Those of the [names] of the app's environment that the shell of a running agent leaves there, sorted: the real program would take itself for a part of that one. */
internal fun visitInherited(names: Set<String>): List<String> =
  names.filter { it == "CLAUDECODE" || it == "CLAUDE_CODE_SESSION_ID" || it == "CLAUDE_CODE_CHILD_SESSION" || it == "CLAUDE_CODE_ENTRYPOINT" || it == "CODEX_THREAD_ID" }.sorted()

/**
 * Why `visit-real` with [words] does not run in this home; null when it does. [realMade]: a real run sent a message here.
 * [standInLeft]: a rehearsal was cut off here, and its made-up adapter can still be in the place of the real one.
 * [inherited]: what the app has of an agent whose shell started it ([visitInherited]).
 */
internal fun visitRealProblem(words: List<String>, realMade: Boolean, standInLeft: Boolean, inherited: List<String> = emptyList()): String? {
  val real = words.size == 1 && words[0] in VISIT_REAL_AGENTS
  val standIn = words.firstOrNull() == "stand-in" && words.size <= 2 && (words.getOrNull(1) ?: "answers") in VISIT_STAND_IN_WAYS
  return when {
    !real && !standIn -> "say claude, codex, or stand-in [${VISIT_STAND_IN_WAYS.joinToString("|")}]"
    realMade -> "a real run was made in this home already: take a new home"
    real && standInLeft -> "a rehearsal was cut off in this home: take a new home"
    real && inherited.isNotEmpty() -> "the app was started from the shell of an agent (${inherited.joinToString()}): start it from a clean one"
    else -> null
  }
}

/** What a run writes into its mark before it sends the message number [n]. */
internal fun visitMark(who: String, n: Int): String = "$who: sending $n ${if (n == 2) "in the terminal" else "from j3"}"

/** The whole mark of a run that sent [n] messages. */
internal fun visitMarks(who: String, n: Int): List<String> = (1..n).map { visitMark(who, it) }

/**
 * Why `visit-real-finish` with [words] does not run in this home; null when it does. It sends what is left of the three
 * messages of a run, so the mark must say what was sent: two of the run of Claude Code, one of that of Codex, either in a rehearsal. [real] is that of a real run,
 * [rehearsed] that of a rehearsal, null for none. [standInLeft], [inherited]: as for [visitRealProblem].
 */
internal fun visitFinishProblem(words: List<String>, real: List<String>?, rehearsed: List<String>?, standInLeft: Boolean, inherited: List<String> = emptyList()): String? {
  val who = words.singleOrNull()?.takeIf { it in VISIT_REAL_AGENTS || it == "stand-in" } ?: return "say claude, codex or stand-in"
  val isReal = who in VISIT_REAL_AGENTS
  val marks = if (isReal) real else rehearsed
  val sent = when (who) {
    "claude" -> listOf(2)
    "codex" -> listOf(1)
    else -> listOf(1, 2)
  }
  return when {
    isReal && standInLeft -> "a rehearsal was cut off in this home"
    isReal && inherited.isNotEmpty() -> "the app was started from the shell of an agent (${inherited.joinToString()}): start it from a clean one"
    !isReal && real != null -> "a real run was made in this home"
    !isReal && !standInLeft -> "no rehearsal was cut off in this home"
    sent.none { marks == visitMarks(who, it) } -> "the home does not say that exactly ${sent.joinToString(" or ")} of the messages went: ${marks ?: "nothing"}"
    else -> null
  }
}

/**
 * The [messages] of a stay without the word [leave] that ended the program, and whether that one was read back, too:
 * the adapter of Claude Code gives a command that it does not know as its own as a message of the user.
 */
internal fun visitSaid(messages: List<VisitMessage>, leave: String): Pair<List<VisitMessage>, Boolean> =
  if (messages.lastOrNull()?.let { it.user && it.text.trim() == leave } == true) messages.dropLast(1) to true else messages to false
