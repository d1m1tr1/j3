package j3.dev

import j3.agents.ModelChoice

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
  if (at < 0) return VisitScreen.Unknown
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
    asked.contains("trust", ignoreCase = true) -> options.indexOfFirst { it.startsWith("Yes") }
    asked.contains("update", ignoreCase = true) -> options.indexOfFirst { it == "Skip" }
    else -> -1
  }
  return VisitScreen.Menu(options, at - first, target.takeIf { it >= 0 })
}

private fun squashed(lines: List<String>): String = lines.joinToString("") { line -> line.filterNot(Char::isWhitespace) }

/** Whether the box of [screen] holds all of [text], also over several lines. */
internal fun visitTyped(screen: String, text: String): Boolean {
  val lines = linesOf(screen)
  val at = lines.indexOfLast { marked(it) != null }
  return at >= 0 && squashed(lines.drop(at)).drop(1).startsWith(squashed(listOf(text)))
}

/** Whether a line of [screen] after the [message], sent last, says nothing but `ok`. */
internal fun visitAnswered(screen: String, message: String): Boolean {
  val lines = linesOf(screen)
  val wanted = squashed(listOf(message))
  // The line in which the message ends: where the lines up to it have it for the last time.
  val whole = squashed(lines)
  val start = whole.lastIndexOf(wanted)
  if (start < 0) return false
  var read = 0
  val end = lines.indexOfFirst { line -> read += line.count { !it.isWhitespace() }; read >= start + wanted.length }
  return lines.drop(end + 1).any { line -> line.filter(Char::isLetter).equals("ok", ignoreCase = true) }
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

/** The agents of a real run of `visit-real`, and the ways of the stand-in: it answers, it never answers in the terminal, it ends at once. */
internal val VISIT_REAL_AGENTS = listOf("claude", "codex")
internal val VISIT_STAND_IN_WAYS = listOf("answers", "silent", "ends")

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
