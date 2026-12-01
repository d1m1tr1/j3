package j3.settings

import j3.agents.AgentState
import j3.agents.VERSION
import j3.git.lineOf
import java.io.File
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/*
 * What an agent's row in Settings › Agents says, the pure parts. j3 keeps nothing an agent's program prints beyond
 * a version-shaped word, shows a path only as j3 itself resolved it, and says of the sign-in one of three phrases
 * and never a name.
 */

/** The vendor's program of an agent as j3 found it: where ([path]; null when not found), its [version] when it printed one, and whether the user [located] it. */
data class CliInfo(val path: String?, val version: String?, val located: Boolean)

/** The name of the vendor's program of a built-in agent; null for any other. */
fun cliName(agentId: String): String? = when (agentId) {
  "claude" -> "claude"
  "codex" -> "codex"
  "antigravity" -> "agy"
  else -> null
}

private const val OUTPUT_READ = 4_096

/**
 * The first word of what `<program> --version` printed that is a version with a dot in it (`2.4.1`, `0.71.0`,
 * `2.12.1-beta.3`; a leading `v` and brackets or a comma around it aside), else null. Only the first 4 KiB are looked at, and nothing else of the output is kept: a word
 * alone could be a key.
 */
fun versionIn(output: String): String? {
  val text = if (output.length > OUTPUT_READ) output.substring(0, OUTPUT_READ) else output
  var i = 0
  val n = text.length
  while (i < n) {
    while (i < n && text[i].isWhitespace()) i++
    var end = i
    while (end < n && !text[end].isWhitespace()) end++
    // A word that goes on past what is read is not whole; a number alone can be a code, so a version has a dot.
    if (end > i && end - i <= 40 && !(end == n && output.length > n)) {
      val word = text.substring(i, end).trim('(', ')', '[', ']', ',', ';', ':').removePrefix("v")
      if ('.' in word && VERSION.matches(word)) return word
    }
    i = end
  }
  return null
}

/**
 * What was [read] of a program's output as text, when at most [limit] bytes of it are kept: with more read than
 * that, the output went on, and the word the limit cuts is dropped whole. A part of a word is no word of the output.
 */
fun wholeWords(read: ByteArray, limit: Int): String {
  if (read.size <= limit) return String(read, Charsets.UTF_8)
  // The byte after the limit says whether the last word ended there.
  var end = limit.coerceAtLeast(0)
  if (!read[end].toInt().toChar().isWhitespace()) while (end > 0 && !read[end - 1].toInt().toChar().isWhitespace()) end--
  return String(read, 0, end, Charsets.UTF_8)
}

/** Why the file at [path] cannot be an agent's program; null when it can: a whole path of a file that is there and can be started. */
fun programProblem(path: String): String? {
  val shown = lineOf(path.take(2_000), 500)
  if (path.isBlank() || !path.startsWith("/") || path.length > 4_096 || path.any { it.isISOControl() }) return "Give the whole path of the program."
  val file = try {
    Path.of(path)
  }
  catch (_: InvalidPathException) {
    return "Give the whole path of the program."
  }
  return try {
    if (!Files.exists(file)) "$shown was not found."
    else if (!Files.isRegularFile(file) || !Files.isExecutable(file)) "$shown cannot be started: it is not an executable file."
    else null
  }
  catch (_: SecurityException) {
    "$shown cannot be started: it is not an executable file."
  }
}

/** [path] with the user's [home] folder written `~`: `~/.local/bin/claude`. Any other path as it is, on one line. */
fun shortPath(path: String, home: String): String {
  val whole = lineOf(path.take(2_000), 500)
  val folder = home.trimEnd('/')
  if (folder.isEmpty() || !folder.startsWith("/")) return whole
  return if (path == folder) "~" else if (path.startsWith("$folder/")) lineOf("~" + path.substring(folder.length).take(2_000), 500) else whole
}

/** The letter mark of an agent: no vendor's logo. [back] and [fore] are colours as `0xRRGGBB`. */
data class AgentMark(val letter: String, val back: Long, val fore: Long)

fun agentMark(id: String, name: String): AgentMark = when (id) {
  "claude" -> AgentMark("C", 0x3A2A22, 0xE8A25C)
  "codex" -> AgentMark("X", 0x22303A, 0x8FC4E8)
  // The catalogue's colour on a dark ground, as Claude's and Codex's marks are drawn.
  "antigravity" -> AgentMark("A", 0x3A2436, 0xD571B5)
  else -> AgentMark(name.trim().firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?", 0x2B2D30, 0xB4B8BF)
}

enum class AgentButton(val label: String) { SIGN_IN(SIGN_IN_BUTTON), TRY_AGAIN(SIGN_IN_AGAIN), CONFIGURE("Configure"), LOCATE("Locate…"), INSTALL("How to install"), REMOVE("Remove") }

const val AGENT_CHECKING: String = "Checking…"
const val SIGNED_IN: String = "signed in"
const val NOT_SIGNED_IN: String = "not signed in"
const val SIGN_IN_UNCHECKED: String = "sign-in not checked"
const val ADAPTER_NOT_STARTED: String = "the adapter did not start"
const val DID_NOT_ANSWER_AS_AGENT: String = "did not answer as an agent does"

/**
 * What the row says of the sign-in: one of three phrases, or that the adapter did not start. Never a name, and
 * never the handshake's own text: what it holds for an agent that did not start can be anything a program said
 * (the Configure dialog may show it; the row does not). Null while nothing is known.
 */
fun signInPhrase(state: AgentState?): String? = when {
  state == null -> null
  !state.found -> ADAPTER_NOT_STARTED
  j3.agents.handshakeFailed(state) -> DID_NOT_ANSWER_AS_AGENT
  state.signedIn == true -> SIGNED_IN
  state.signedIn == false -> NOT_SIGNED_IN
  else -> SIGN_IN_UNCHECKED
}

/** A built-in agent's row: its [line], its [status] (none while checking and for a program that was not found) and its [buttons]. */
data class AgentRowFacts(val line: String, val status: AgentDot?, val buttons: List<AgentButton>)

/**
 * The row of a built-in agent from its vendor's program ([cli]; null while it is looked for) and the handshake's
 * [state] (null while it runs): `2.4.1 · ~/.local/bin/claude · signed in`, the parts that are not known left out;
 * `Ready` unless it is not signed in; `Configure`. A program that was not found: `Not found on PATH`, or `Not found
 * at <path>` for one the user located, with `Locate…` and `How to install`.
 */
fun agentRowFacts(cli: CliInfo?, state: AgentState?, home: String): AgentRowFacts {
  if (cli == null) return AgentRowFacts(AGENT_CHECKING, null, emptyList())
  val path = cli.path
  if (path == null) return AgentRowFacts("Not found on PATH", null, listOf(AgentButton.LOCATE, AgentButton.INSTALL))
  if (cli.located && programProblem(path) != null) return AgentRowFacts("Not found at ${shortPath(path, home)}", null, listOf(AgentButton.LOCATE, AgentButton.INSTALL))
  val line = listOfNotNull(cli.version?.takeIf { VERSION.matches(it) }, shortPath(path, home), signInPhrase(state)).joinToString(" · ")
  val status = if (state != null && (!state.found || j3.agents.handshakeFailed(state))) null else if (state?.signedIn == false) AgentDot.ATTENTION else AgentDot.READY
  return AgentRowFacts(line, status, listOf(AgentButton.CONFIGURE))
}

/** The row of an agent the user added: its command, `Ready` when its program is there; else what is wrong with it. `Configure` and `Remove`. */
fun customRowFacts(command: List<String>, problem: String?): AgentRowFacts =
  if (problem != null) AgentRowFacts(lineOf(problem.take(2_000), 500), null, listOf(AgentButton.CONFIGURE, AgentButton.REMOVE))
  else AgentRowFacts(lineOf(command.take(50).joinToString(" ").take(2_000), 500), AgentDot.READY, listOf(AgentButton.CONFIGURE, AgentButton.REMOVE))

/** The vendor's page that says how to install a built-in agent's program; null for any other agent. */
fun installPage(agentId: String): String? = when (agentId) {
  "claude" -> "https://code.claude.com/docs"
  "codex" -> "https://github.com/openai/codex#readme"
  else -> j3.agents.AGENT_CATALOG.firstOrNull { it.id == agentId && !it.builtIn }?.installUrl?.takeIf { it.isNotEmpty() }
}

/**
 * [env] with the folder of the [located] program put first on `PATH`, for that agent's probe, sign-in terminal and
 * sessions. Unchanged for none, and for a path with a [programProblem]: nothing is put on an agent's `PATH` for a
 * program that is gone.
 */
fun withProgram(env: Map<String, String>, located: String?): Map<String, String> {
  if (located == null || programProblem(located) != null) return env
  val folder = located.substringBeforeLast('/').ifEmpty { "/" }
  // A folder with the separator in its name would be read as two entries, one of them not whole.
  if (File.pathSeparator in folder) return env
  val path = env["PATH"]
  val rest = path?.split(File.pathSeparator)?.filter { it.isNotEmpty() && it != folder }.orEmpty()
  return env + ("PATH" to (listOf(folder) + rest).joinToString(File.pathSeparator))
}
