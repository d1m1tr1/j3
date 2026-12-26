package j3.settings

import j3.agents.AgentState
import j3.agents.FileMark
import j3.agents.InstalledProgram
import j3.agents.ProgramFound
import j3.agents.Readiness
import j3.agents.ReadyState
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

/**
 * The vendor's program of an agent as j3 found it: where ([path]; null when not found), its [version] when it
 * printed one, whether the user [located] it, and whether its own help lists an update command ([updates]).
 * [gone]: the user located it at [path], and it is not there any more or cannot be started. [program] is its file.
 */
data class CliInfo(
  val path: String?, val version: String?, val located: Boolean, val updates: Boolean = false, val gone: Boolean = false, val program: InstalledProgram? = null,
  /** Where the updates of the agent are turned off; null: they are not, as far as j3 can read. */
  val updatesOff: j3.agents.Found? = null,
)

/** This as a program of [agentId] that was looked for. */
internal fun CliInfo.found(agentId: String): ProgramFound = when {
  path == null -> ProgramFound.Missing
  gone -> ProgramFound.LocatedGone(path)
  else -> ProgramFound.There(program ?: InstalledProgram(agentId, path, path, FileMark(path, 0, 0), located, script = true))
}

/** The program that [this] knows, as a row shows it; null while it was not looked for. */
internal val Readiness.cli: CliInfo?
  get() = when (val found = found) {
    null -> null
    ProgramFound.Missing -> CliInfo(null, null, located = false, updatesOff = updatesOff)
    is ProgramFound.LocatedGone -> CliInfo(found.path, null, located = true, gone = true, updatesOff = updatesOff)
    is ProgramFound.There -> CliInfo(found.program.path, version, found.program.located, updates, program = found.program, updatesOff = updatesOff)
  }

/** What a row makes of [readiness] while [asking] says whether the agent is asked now: `Checking…` then, and before anything is known. */
internal fun rowCheck(readiness: Readiness?, asking: AgentCheck?): AgentCheck? = when {
  asking == AgentCheck.Checking -> AgentCheck.Checking
  readiness == null || readiness.state == ReadyState.NOT_CHECKED -> null
  // Its program was found by a start, and nobody asked the agent.
  else -> AgentCheck.Known(readiness.check ?: AgentState(true, null, null, j3.agents.SIGN_IN_NOT_CHECKED))
}

/** The name of the vendor's program of a built-in agent, a catalogue agent's the first word of its command; null for any other. */
fun cliName(agentId: String): String? = when (agentId) {
  "claude" -> "claude"
  "codex" -> "codex"
  else -> j3.agents.AGENT_CATALOG.firstOrNull { it.id == agentId && !it.builtIn }?.commands?.firstOrNull()?.firstOrNull()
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

/**
 * Why the file at [path] cannot be an agent's program; null when it can: a whole path of a file that is there and can
 * be started. On [windows] a whole path starts with a drive or is a share, and a file is enough: Windows has no mode bits.
 */
fun programProblem(path: String, windows: Boolean = j3.agents.ON_WINDOWS): String? {
  val shown = lineOf(path.take(2_000), 500)
  val whole = if (windows) j3.agents.isWholeWindowsPath(path) else path.startsWith("/")
  if (path.isBlank() || !whole || path.length > 4_096 || path.any { it.isISOControl() }) return "Give the whole path of the program."
  val file = try {
    Path.of(path)
  }
  catch (_: InvalidPathException) {
    return "Give the whole path of the program."
  }
  return try {
    if (!Files.exists(file)) "$shown was not found."
    else if (!Files.isRegularFile(file) || (!windows && !Files.isExecutable(file))) "$shown cannot be started: it is not an executable file."
    else null
  }
  catch (_: SecurityException) {
    "$shown cannot be started: it is not an executable file."
  }
}

/** [path] with the user's [home] folder written `~`: `~/.local/bin/claude`. Any other path as it is, on one line. */
fun shortPath(path: String, home: String, windows: Boolean = j3.agents.ON_WINDOWS): String {
  val form = j3.pathForm(path, windows)
  val whole = lineOf(j3.shownFullPath(form.take(2_000), windows), 500)
  val folder = j3.pathForm(home, windows).trimEnd('/')
  if (folder.isEmpty() || !j3.isWholePath(folder, windows)) return whole
  return if (form == folder) "~" else if (form.startsWith("$folder/")) lineOf(j3.shownFullPath("~" + form.substring(folder.length).take(2_000), windows), 500) else whole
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

enum class AgentButton(val label: String) {
  SIGN_IN(SIGN_IN_BUTTON), TRY_AGAIN(SIGN_IN_AGAIN), CONFIGURE("Configure"), LOCATE("Locate…"), INSTALL("How to install"), REMOVE("Remove"),
  /** Opens the window Install. */
  INSTALL_HERE(j3.agents.versionWord("install.button")),
  /** Opens the vendor's page, as [INSTALL] does, for a program that is too old. */
  UPDATE("How to update"),
  /** Runs the CLI's own update command in a terminal: only for a CLI whose help lists it. */
  RUN_UPDATE(j3.agents.UPDATE_LABEL),
  /** Shows the terminal of the agent's last update again. */
  OPEN_TERMINAL("Open terminal"),
  /** Asks the agent again: its program did not answer as an agent does. */
  RETRY("Try again"),
  /** A quiet link that runs the CLI's own update command, as [RUN_UPDATE] does: j3 cannot tell whether there is a newer version. */
  CHECK_FOR_UPDATES("Check for updates"),
  /** The user says that an update, whose process j3 cannot see, has ended. */
  HAS_ENDED(j3.agents.versionWord("gate.hasEnded")),
}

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
  if (cli.gone) return AgentRowFacts("Not found at ${shortPath(path, home)}", null, listOf(AgentButton.LOCATE, AgentButton.INSTALL))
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
fun withProgram(env: Map<String, String>, located: String?, windows: Boolean = j3.agents.ON_WINDOWS): Map<String, String> {
  if (located == null || programProblem(located, windows) != null) return env
  return programFolderFirst(env, programFolder(located, windows), windows)
}

/** The folder of the program at the whole path [located]: before its last `/`, or on [windows] its last `/` or `\`. */
fun programFolder(located: String, windows: Boolean): String {
  val at = if (windows) maxOf(located.lastIndexOf('/'), located.lastIndexOf('\\')) else located.lastIndexOf('/')
  val folder = located.substring(0, at.coerceAtLeast(0)).ifEmpty { if (windows) located.take(3) else "/" }
  // `C:` alone is the folder the drive is in at the moment, not its top: `C:\` is.
  return if (windows && folder.length == 2 && folder[1] == ':') "$folder\\" else folder
}

/** [env] with [folder] first on `PATH`, once. On [windows] the entries are split at `;`, and a `Path` in other letters is that PATH. */
fun programFolderFirst(env: Map<String, String>, folder: String, windows: Boolean): Map<String, String> {
  val separator = if (windows) ";" else ":"
  // A folder with the separator in its name would be read as two entries, one of them not whole.
  if (separator in folder) return env
  val path = j3.agents.pathOf(env, windows)
  val rest = path?.split(separator)?.filter { it.isNotEmpty() && it != folder }.orEmpty()
  val others = if (windows) env.filterKeys { !it.equals("PATH", ignoreCase = true) } else env
  return others + ("PATH" to (listOf(folder) + rest).joinToString(separator))
}

/**
 * A control of a row of the Agents board: what a press does ([button]), its [label], whether it is drawn as a
 * [link], what it says under the pointer ([tip]; null for nothing), whether it is drawn as a primary button
 * ([primary]), and whether it can be pressed ([enabled]).
 */
data class RowAction(val button: AgentButton, val label: String, val link: Boolean, val tip: String? = null, val primary: Boolean = false, val enabled: Boolean = true)

/** Where the update of an agent stands, as its row shows it. */
sealed interface UpdateRun {
  /** The update's command runs; [terminalShown]: its terminal is open. [unseen]: j3 cannot see whether it has ended. */
  data class Running(val terminalShown: Boolean, val unseen: Boolean = false) : UpdateRun

  /** The terminal's program ended with [exit] (null: not known); [before] is the version before it. */
  data class Ended(val before: String?, val exit: Int?, /** The path of the program that was updated; null: not said. */ val program: String? = null) : UpdateRun
}

/** The `Show in pickers` switch of a row: [on], and whether it can be pressed ([enabled]). */
data class PickerSwitch(val on: Boolean, val enabled: Boolean, /** Why it cannot be turned on, under the pointer. */ val tip: String? = null)

/**
 * A row of Settings › Agents as the Agents board draws it: the letter [mark], the [name], under it the [words] in
 * the colour of [tone] (in the monospace face for a command: [mono]), the [actions] at the right, then the [switch]
 * (null: none).
 */
data class AgentsPageRow(
  val id: String, val name: String, val mark: AgentMark, val words: String, val tone: j3.agents.RowTone, val actions: List<RowAction>,
  val switch: PickerSwitch?, val mono: Boolean = false,
  /** The end of [words] drawn bold: a newer version. Null: none. */
  val strong: String? = null,
  /** What the words say under the pointer. Null: nothing. */
  val wordsTip: String? = null,
  /** A line under the words. Null: none. */
  val extraLine: String? = null,
  /** The dim line of where the newest version came from. Null: none. */
  val source: SourceLine? = null,
  /** The program and the version that the row shows: a press of Update is for these. Null: no program that can update itself. */
  val update: UpdateOffer? = null,
  /** Its words and its `Open terminal` are those of an install, and not of an update. */
  val ofInstall: Boolean = false,
  /** Which group of the list it stands in. */
  val group: AgentGroup = AgentGroup.INSTALLED,
  /** The last line, of an agent that j3 starts through an adapter. Null: none. */
  val adapter: AdapterLine? = null,
)

/** The groups of the agents: those that are there, those that are not, and those that j3 cannot run yet, which stand last. */
enum class AgentGroup { INSTALLED, OTHERS, UNSUPPORTED }

/** The [rows] of the installed agents in their order, and the others in that of the alphabet. */
fun grouped(rows: List<AgentsPageRow>): Pair<List<AgentsPageRow>, List<AgentsPageRow>> {
  val (installed, others) = rows.partition { it.group == AgentGroup.INSTALLED }
  return installed to others.sortedWith(compareBy({ it.group }, { it.name.lowercase() }))
}

private fun buttonOf(control: j3.agents.RowControl): AgentButton = when (control) {
  j3.agents.RowControl.CONFIGURE -> AgentButton.CONFIGURE
  j3.agents.RowControl.SIGN_IN -> AgentButton.SIGN_IN
  j3.agents.RowControl.UPDATE -> AgentButton.UPDATE
  j3.agents.RowControl.LOCATE -> AgentButton.LOCATE
  j3.agents.RowControl.INSTALL -> AgentButton.INSTALL
  j3.agents.RowControl.RETRY -> AgentButton.RETRY
}

/**
 * The state of [entry]'s row from its check ([check]) and its program ([cli]); null while the agent is asked. An
 * entry without a command is not supported whatever was asked. The agent is there only when its program is: a check
 * alone, which can be of the adapter, says nothing of that.
 */
fun catalogRowState(entry: j3.agents.AgentCatalogEntry, check: AgentCheck?, cli: CliInfo?): j3.agents.AgentRowState? {
  if (entry.commands.isEmpty() && !entry.builtIn) return j3.agents.AgentRowState.NotSupported(entry.checkedOn)
  val state = (check as? AgentCheck.Known)?.state ?: return null
  return readyRowState(entry, Readiness(entry.id, (cli ?: CliInfo(null, null, false)).found(entry.id), cli?.version, entry.minVersion, state))
}

/** The state of [entry]'s row from what is known of the agent, asked in the order of [ReadyState]. One that was not checked yet counts as found. */
fun readyRowState(entry: j3.agents.AgentCatalogEntry, ready: Readiness): j3.agents.AgentRowState {
  if (entry.commands.isEmpty() && !entry.builtIn) return j3.agents.AgentRowState.NotSupported(entry.checkedOn)
  return when (ready.state) {
    ReadyState.NOT_CHECKED -> j3.agents.AgentRowState.Found(null)
    ReadyState.NOT_INSTALLED -> j3.agents.AgentRowState.NotInstalled
    ReadyState.LOCATED_GONE -> j3.agents.AgentRowState.LocatedGone((ready.found as ProgramFound.LocatedGone).path)
    ReadyState.TOO_OLD -> j3.agents.AgentRowState.TooOld(ready.version.orEmpty(), ready.minimum.orEmpty())
    ReadyState.CHECKED -> {
      val state = ready.check ?: AgentState(true, null, null, j3.agents.SIGN_IN_NOT_CHECKED)
      // A program that is there and did not answer the handshake as an agent does has failed; one without an ACP mode is not supported.
      val failed = j3.agents.handshakeFailed(state) && state.detail != j3.agents.NO_ACP_MODE && state.detail != j3.agents.HELP_CHECK_FAILED
      // The version that a check of a built-in agent gives is its adapter's.
      val version = ready.version ?: state.version.takeIf { !entry.builtIn }
      j3.agents.catalogState(entry, (ready.found as? ProgramFound.There)?.program?.path.orEmpty(), state.copy(found = state.found && !failed, version = version))
    }
  }
}

private fun runs(state: j3.agents.AgentRowState?): Boolean = state is j3.agents.AgentRowState.Ready || state is j3.agents.AgentRowState.Found

/**
 * The row of [entry] under the agent's [name]: `Checking…` while it is asked, else the board's words, tone and
 * controls for its state ([j3.agents.rowWords], [j3.agents.rowTone], [j3.agents.rowControls]; `Sign in in
 * terminal` only with a confirmed sign-in command). The switch is there for an agent that could run; it can be
 * pressed, and is on unless [hidden], for one that runs or only needs a sign-in. [after] is the sign-in before the
 * user's last sign-in in a terminal: a row still not signed in says so.
 */
fun catalogPageRow(
  entry: j3.agents.AgentCatalogEntry, name: String, check: AgentCheck?, cli: CliInfo?, hidden: Set<String>, after: SignedIn? = null,
  /** Where the agent's update stands; null: none ran since the page opened. */
  update: UpdateRun? = null,
  /** How many threads of the agent are working: Update waits for them. */
  working: Int = 0,
  /** Whether a one-off request of the agent runs: Update waits for it too. */
  requests: Boolean = false,
  /** The user's folder, written `~` in the path of a located program. */
  home: String = "",
  /** What the row offers from the newest version j3 knows; null: no look gave an answer yet. */
  offer: j3.agents.Offer? = null,
  /** What j3 knows of the newest version: the place and Claude's settings, for the words of [offer]. */
  newest: Newest? = null,
  /** What became of the last press of Update, when it did not begin. */
  refused: UpdateStart? = null,
  /** Whether j3 can help to install the agent on this computer ([j3.agents.canInstallHere]). */
  installs: Boolean = false,
  /** Where the agent's install stands; null: none ran, or its end is said no more. */
  install: InstallRun? = null,
): AgentsPageRow {
  val mark = j3.agents.catalogMark(entry)
  val state = catalogRowState(entry, check, cli)
  val canSwitch = j3.agents.hasSwitch(entry)
  val running = update as? UpdateRun.Running
  val installFirst = PickerSwitch(on = false, enabled = false, tip = j3.agents.versionWord("switch.installFirst", name)).takeIf { canSwitch }
  if (install != null && install.isOpen) {
    val unseen = install is InstallRun.Unseen
    val shown = (install as? InstallRun.Running)?.terminalShown == true || (install as? InstallRun.Unseen)?.terminalShown == true
    return AgentsPageRow(
      entry.id, name, mark, j3.agents.versionWord(if (unseen) "gate.installUnseen" else "install.row", name), j3.agents.RowTone.DIM,
      listOfNotNull(
        RowAction(AgentButton.OPEN_TERMINAL, AgentButton.OPEN_TERMINAL.label, true).takeIf { !shown },
        RowAction(AgentButton.HAS_ENDED, AgentButton.HAS_ENDED.label, true, tip = j3.agents.versionWord("gate.hasEndedTip")).takeIf { unseen },
      ),
      installFirst, group = AgentGroup.OTHERS, ofInstall = true,
    )
  }
  if (state == null && running == null) {
    return AgentsPageRow(entry.id, name, mark, AGENT_CHECKING, j3.agents.RowTone.DIM, emptyList(), PickerSwitch(entry.id !in hidden, true).takeIf { canSwitch })
  }
  val program = cli?.path?.takeIf { cli.updates && hasProgram(state) }
  val stillNot = after == SignedIn.NO && state == j3.agents.AgentRowState.NeedsSignIn
  // With updates turned off nothing here starts the command.
  val off = cli?.updatesOff != null || offer == j3.agents.Offer.TurnedOff
  // A failed update is said also when the check finds no program after it: the terminal says why.
  val ended = (update as? UpdateRun.Ended)?.takeIf { state != null && (hasProgram(state) || it.exit != 0) && (it.program == null || cli?.path == null || it.program == cli.path) }
  val failed = ended != null && ended.exit != 0
  // After an update that ended well, the new look says what is true; the end words stand until it answered.
  val endWords = ended?.takeIf { failed || offer == null }?.let { j3.agents.updateEndWords(it.before, cli?.version, it.exit, j3.agents.rowWords(state!!, name, home).substringBefore(" · ")) }
  val said = offer?.takeIf { running == null && endWords == null && hasProgram(state) }?.let { j3.agents.offerWords(it, name, newest?.place, newest?.claude, home, off = cli?.updatesOff ?: newest?.claude?.updatesOff) }
  val words = when {
    running?.unseen == true -> j3.agents.unseenWords()
    running != null -> j3.agents.updatingWords(name)
    endWords != null -> endWords + (if (off) offWords(name) else "")
    else -> j3.agents.rowWords(state!!, name, home) + (if (stillNot) " · still not signed in" else "") + (said?.words?.let { " · $it" } ?: "")
  }
  val tooOld = state is j3.agents.AgentRowState.TooOld || state is j3.agents.AgentRowState.NoAcpMode
  val tone = when {
    running != null -> j3.agents.RowTone.DIM
    failed -> j3.agents.RowTone.BAD
    offer == j3.agents.Offer.TurnedOff && said != null && !tooOld -> j3.agents.RowTone.DIM
    else -> j3.agents.rowTone(state!!)
  }
  val controls = state?.let { j3.agents.rowControls(it, canSignIn = signInArgv(entry.id, null) != null) }.orEmpty()
  val missing = state == j3.agents.AgentRowState.NotInstalled || state is j3.agents.AgentRowState.LocatedGone
  // The end of an install that left no program and said why: until the program is there, or the page opens again.
  val installFailed = (install as? InstallRun.NotThere)?.takeIf { missing && it.exit != 0 && ended == null && running == null }
  // Update only for a newer version known for this install, a program too old for j3, a failed update, and while one runs.
  val updating = (program != null && !off && (tooOld || failed || offer is j3.agents.Offer.Newer)) || running != null
  val shownProgram = (program ?: cli?.path)?.let { if (cli?.located == true) shortPath(it, home) else it.substringAfterLast('/') }
  val updateButton = (program ?: cli?.path)?.takeIf { updating }?.let { path ->
    val shown = if (cli?.located == true) shortPath(path, home) else path.substringAfterLast('/')
    val waits = (working > 0 || requests) && running == null
    RowAction(
      AgentButton.RUN_UPDATE, j3.agents.UPDATE_LABEL, false, tip = if (waits) waitsTip(working, name) else refusedTip(refused, name)?.takeIf { running == null } ?: j3.agents.updateTip(shown),
      // An outlined button: the bold "… is available" carries the news, and a view has one primary at most.
      enabled = running == null && !waits,
    )
  }
  // Not known: the quiet link runs the same command, and says that j3 cannot tell.
  val check = program?.takeIf { !off && updateButton == null && offer is j3.agents.Offer.NotKnown }?.let {
    RowAction(AgentButton.CHECK_FOR_UPDATES, AgentButton.CHECK_FOR_UPDATES.label, true, tip = if (working > 0 || requests) waitsTip(working, name) else refusedTip(refused, name) ?: j3.agents.checkForUpdatesTip(name, shownProgram ?: it),
      enabled = working == 0 && !requests)
  }
  // A newer version of a program that does not update itself: its maker says how.
  val howToNewer = RowAction(AgentButton.UPDATE, AgentButton.UPDATE.label, true).takeIf { program == null && !off && !tooOld && running == null && hasProgram(state) && offer is j3.agents.Offer.Newer && installPage(entry.id) != null }
  // The way that is left for a program that is too old and does not update itself.
  val howTo = controls.firstOrNull { it == j3.agents.RowControl.UPDATE }?.takeIf { tooOld && updateButton == null }?.let { RowAction(buttonOf(it), it.label, it.link) }
  val actions = when {
    failed -> listOfNotNull(updateButton, howTo, RowAction(AgentButton.OPEN_TERMINAL, "Open terminal", true))
    else -> listOfNotNull(updateButton, check, howToNewer) +
            listOfNotNull(RowAction(AgentButton.OPEN_TERMINAL, AgentButton.OPEN_TERMINAL.label, true).takeIf { installFailed != null }) +
            controls.filter { updateButton == null || it != j3.agents.RowControl.UPDATE }.map {
              if (it == j3.agents.RowControl.INSTALL && installs) RowAction(AgentButton.INSTALL_HERE, AgentButton.INSTALL_HERE.label, false) else RowAction(buttonOf(it), it.label, it.link)
            } +
            listOfNotNull(
              RowAction(AgentButton.OPEN_TERMINAL, "Open terminal", true).takeIf { running != null && (running.unseen || !running.terminalShown) },
              RowAction(AgentButton.HAS_ENDED, AgentButton.HAS_ENDED.label, true, tip = j3.agents.versionWord("gate.hasEndedTip")).takeIf { running?.unseen == true },
            )
  }
  val switchable = runs(state) || state == j3.agents.AgentRowState.NeedsSignIn
  val switch = when {
    !canSwitch || state is j3.agents.AgentRowState.NotSupported -> null
    missing -> installFirst
    else -> PickerSwitch(switchable && entry.id !in hidden, switchable, tip = if (tooOld) j3.agents.versionWord("switch.updateFirst", name) else null)
  }
  val group = if (state is j3.agents.AgentRowState.NotSupported) AgentGroup.UNSUPPORTED else if (missing) AgentGroup.OTHERS else AgentGroup.INSTALLED
  if (installFailed != null) return AgentsPageRow(
    entry.id, name, mark, installFailed.exit?.let { j3.agents.versionWord("install.rowFailed", "$it") } ?: j3.agents.versionWord("install.rowFailedNoCode"), j3.agents.RowTone.BAD, actions, switch, group = group, ofInstall = true,
  )
  return AgentsPageRow(entry.id, name, mark, words, tone, actions, switch, group = group, strong = said?.strong, wordsTip = said?.tip, extraLine = said?.extraLine,
                       update = cli?.program?.takeIf { cli.updates }?.let { shown -> UpdateOffer(entry.id, name, shown, cli.version, newest?.version?.takeIf { newest.place != null && !newest.failed && newest.program == shown.path }) })
}

/** What a failed update says after its words when updates are turned off since. */
private fun offWords(name: String): String = j3.agents.offerWords(j3.agents.Offer.TurnedOff, name, null, null, "").words?.let { " · $it" }.orEmpty()

/** What `Update` waits for, under the pointer: [working] threads of the agent [name], else its one-off request. */
private fun waitsTip(working: Int, name: String): String = if (working > 0) j3.agents.updateWaitsTip(working, name) else j3.agents.updateWaitsForRequestTip(name)

/** Whether a row in [state] stands for a program that is there: only such a program can update itself. */
private fun hasProgram(state: j3.agents.AgentRowState?): Boolean =
  state != null && state != j3.agents.AgentRowState.NotInstalled && state !is j3.agents.AgentRowState.LocatedGone && state !is j3.agents.AgentRowState.NotSupported

/**
 * The state of each agent of [ids] for the pickers, by the [book]. One that was not checked yet can be picked: the
 * start checks for itself. An agent with no row of the catalogue (Replay, the user's) can run unless it was not found.
 */
private fun pickerStates(ids: List<String>, book: Map<String, Readiness>): Map<String, j3.agents.AgentRowState> = ids.associateWith { id ->
  val entry = j3.agents.AGENT_CATALOG.firstOrNull { it.id == id }
  val ready = book[id] ?: Readiness(id, null, null, null, null)
  when {
    // An agent the user added runs when its program was found; Replay is j3's own.
    entry == null -> if (ready.check?.found == false) j3.agents.AgentRowState.NotInstalled else j3.agents.AgentRowState.Ready(null)
    else -> readyRowState(entry, ready)
  }
}

/** Whether a thread of the agent can be started, as far as j3 knows: its program is there and accepted, or was not looked for yet. */
fun canStart(ready: Readiness?): Boolean = when (ready?.state) {
  null, ReadyState.NOT_CHECKED -> true
  ReadyState.CHECKED -> ready.check?.found != false
  else -> false
}

/**
 * The agents of a picker, as the Agents board draws it, of [all] (id and name, in their order): those that can run
 * and are not [hidden], and the [chosen] one whatever it is; and whether `More agents…` is drawn under them: when
 * an agent exists that is not listed, the catalogue's agents without a command among them.
 */
fun pickerChoices(all: List<Pair<String, String>>, book: Map<String, Readiness>, hidden: Set<String>, chosen: String?): Pair<List<Pair<String, String>>, Boolean> {
  val ids = all.map { it.first }
  val order = ids + j3.agents.AGENT_CATALOG.map { it.id }.filter { it !in ids }
  val (listed, more) = j3.agents.pickerAgents(pickerStates(ids, book), ids.toSet() - hidden, order)
  val kept = listed.toSet() + listOfNotNull(chosen)
  return all.filter { it.first in kept } to more
}

/**
 * What stands beside `More agents…`: how many of the agents of [ids] need a sign-in; else how many can be installed here
 * ([installs]), or `Install one` when the picker lists [none]; null for nothing.
 */
fun pickerHint(ids: List<String>, book: Map<String, Readiness>, none: Boolean = false, installs: (String) -> Boolean = { j3.agents.canInstallHere(it) }): String? =
  pickerStates(ids, book).filterKeys { id -> j3.agents.AGENT_CATALOG.any { it.id == id } }.let { states ->
    j3.agents.moreAgentsHint(states) ?: when (val count = states.count { (id, state) -> (state == j3.agents.AgentRowState.NotInstalled || state is j3.agents.AgentRowState.LocatedGone) && installs(id) }) {
      0 -> null
      else -> if (none) j3.ui.chat.pickerWord("installOne") else j3.ui.chat.pickerWord("canInstall", "$count")
    }
  }

/** The order of the catalogue's rows on the Agents board (`docs/design/2026-12-01-phase-11/Agents`); the pickers keep the catalogue's. */
val AGENTS_BOARD_ORDER: List<String> = listOf("claude", "codex", "opencode", "gemini", "cursor", "copilot", "grok", "antigravity")

/**
 * The rows of the Agents page: every agent of the [catalog] in the Agents board's order ([AGENTS_BOARD_ORDER]; one
 * the board does not draw after them), also one j3 cannot start (it says it is not supported), then the other
 * agents of [shown] (Replay, the user's) in their order. [rowOf] makes each row.
 */
fun <R> pageRows(shown: List<AgentShown>, catalog: List<j3.agents.AgentCatalogEntry>, rowOf: (AgentShown) -> R): List<R> {
  val ordered = catalog.sortedBy { entry -> AGENTS_BOARD_ORDER.indexOf(entry.id).let { if (it < 0) Int.MAX_VALUE else it } }
  val listed = ordered.map { entry -> shown.firstOrNull { it.id == entry.id && it.command == null } ?: AgentShown(entry.id, entry.name) }
  val ids = catalog.map { it.id }.toSet()
  return (listed + shown.filter { it.id !in ids || it.command != null }).map(rowOf)
}

/** [hidden] with [id] put in, or taken out when it is there: a press of the `Show in pickers` switch. */
fun flipped(hidden: List<String>, id: String): List<String> = if (id in hidden) hidden.filter { it != id } else hidden + id

/** The dim line under a row: [before], then the [place] (a press opens [address]; null: no place), then [after]. */
data class SourceLine(val before: String, val place: String?, val address: String?, val after: String)

/** How long ago [ms] is, compact as the design system writes durations: `just now`, `2m ago`, `3h ago`. */
fun agoWords(ms: Long): String = when {
  ms < 60_000 -> "just now"
  ms < 60 * 60_000 -> "${ms / 60_000}m ago"
  else -> "${ms / (60 * 60_000)}h ago"
}

/**
 * The line under a row that says how the agent was installed, where its newest version came from and when ([now] is
 * the time of drawing). Null with the switch off, before an answer, and with updates turned off. It says only what j3
 * knows: a failure names its host and its own time. On the `stable` channel it says `version`, never `newest`.
 */
fun sourceLine(newest: Newest?, switchOn: Boolean, now: Long, home: String): SourceLine? {
  if (!switchOn || newest == null) return null
  val claude = newest.claude
  if (claude?.updatesOff != null) return null
  val installed = newest.install?.let { j3.agents.installWords(it) }
  claude?.unreadable?.firstOrNull()?.let { file ->
    return SourceLine(listOfNotNull(installed, "j3 could not read " + shortPath(file, home)).joinToString(" · "), null, null, "")
  }
  val place = newest.place ?: return SourceLine(listOfNotNull(installed, "j3 knows no public place that names the newest version").joinToString(" · "), null, null, "")
  val checked = newest.checkedAt?.let { " · checked " + agoWords((now - it).coerceAtLeast(0)) }.orEmpty()
  if (newest.failed) return SourceLine("", place.said, place.address, " did not answer$checked")
  if (newest.version == null) return SourceLine("", place.said, place.address, " gave an answer j3 cannot read$checked")
  val channel = place.channel?.let { c -> (claude?.channelFrom as? j3.agents.Found.File)?.let { "${c.word} channel, from " + shortPath(it.path, home) } }
  val what = if (place.channel == j3.agents.Channel.STABLE) "version from" else "newest version from"
  return SourceLine((listOfNotNull(installed, channel) + what).joinToString(" · ") + " ", place.said, place.address, checked)
}
