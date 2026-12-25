package j3.agents

import j3.agents.acp.ProcessAgentConnection
import j3.git.lineOf
import j3.settings.AgentMark
import j3.settings.CustomAgent
import j3.settings.SIGNED_IN
import j3.settings.SIGN_IN_UNCHECKED
import j3.settings.installPage

/*
 * The agents j3 knows by name, and what a row of Settings › Agents says of each: the pure parts. j3 installs none
 * of them and starts one only to ask whether it is an agent. An entry has a command only when the vendor's own
 * documentation names it: the page and the day it was read stand beside it. An agent whose command j3 could not
 * read there is a row without a command, never a guess.
 *
 * A row says `signed in`, never as whom, and nothing a program printed but a version.
 */

/**
 * One agent of the catalogue. [mark] and [colour] (`0xRRGGBB`) are j3's own letter mark: no vendor's logo.
 * [commands] are the ways to start the agent speaking ACP on its standard input and output, each an argv whose
 * first word is looked for on `PATH`; empty when none is confirmed. [loginCommand] is the argv of the vendor's
 * sign-in, run in a terminal the user sees; null when none is confirmed. [docsSource] is the vendor's page the
 * commands were read from on [checkedOn]. [installUrl] is the vendor's page on installing; empty when none was
 * read. [minVersion] is the oldest version that will do, when a vendor's page or the pinned adapter names one. A [builtIn] agent is
 * started by j3's own definition and has no command here.
 */
data class AgentCatalogEntry(
  val id: String, val name: String, val mark: String, val colour: Int, val commands: List<List<String>>, val loginCommand: List<String>?,
  val installUrl: String, val docsSource: String, val checkedOn: String, val minVersion: String?, val builtIn: Boolean = false,
  val usageCommand: String? = null, val statusCommand: List<String>? = null,
  /** As [AgentDefinition.askingUnproven]: true until a trial with a prompt has shown that it asks before it changes a file. */
  val askingUnproven: Boolean = true,
)

private const val CHECKED = "2026-12-01"

/**
 * The catalogue, in the order of the pickers. Each command was read on 2026-12-01 on the page beside it:
 * - OpenCode: "`opencode acp` runs OpenCode as an Agent Client Protocol agent"; "Sign in from a terminal before
 *   you start the ACP client: `opencode auth login`".
 * - Gemini CLI: "To start Gemini CLI in ACP mode, use the `--acp` flag: `gemini --acp`". No sign-in command is
 *   named there.
 * - GitHub Copilot CLI: "`copilot --acp --stdio`" (stdio "the recommended setup for IDE integration"; "in public
 *   preview and subject to change"). Its sign-in is the `/login` command inside the program: no argv.
 * - Grok Build: no command, by the user's word of 2026-12-01 ("Grok Build is not supported"), though its page
 *   names `grok agent stdio`. Its row says it is not supported.
 * - Antigravity: "`agy acp [flags]`", registered as command `agy` with the argument `acp`; "Sign in once with an
 *   interactive `agy` session, or run `agy acp --login`". Nice to have, so last; its command is still to be
 *   confirmed by a real handshake on the user's machine.
 * - Cursor: no command. Every page of its documentation that was asked for on that day answered with a redirect
 *   to another vendor's pages, so nothing could be read from Cursor itself.
 * No page names a version that is needed. Those of Claude Code and Codex are the lowest that the pinned adapters name
 * (`minimumClaudeCodeVersion`, `minimumCodexVersion`): they are set again with each new pin.
 */
val AGENT_CATALOG: List<AgentCatalogEntry> = listOf(
  AgentCatalogEntry("claude", "Claude", "C", 0xE08855, emptyList(), null, installPage("claude").orEmpty(), "", CHECKED, "2.1.327", builtIn = true),
  AgentCatalogEntry("codex", "Codex", "X", 0x6B9BFA, emptyList(), null, installPage("codex").orEmpty(), "", CHECKED, "0.166.0", builtIn = true),
  AgentCatalogEntry(
    "opencode", "OpenCode", "O", 0x5FAD65, listOf(listOf("opencode", "acp")), listOf("opencode", "auth", "login"),
    "https://opencode.ai/docs/", "https://opencode.ai/docs/acp/", CHECKED, null,
  ),
  AgentCatalogEntry("cursor", "Cursor", "U", 0xC8CCD4, emptyList(), null, "", "https://cursor.com/docs/cli/acp", CHECKED, null),
  AgentCatalogEntry(
    "gemini", "Gemini CLI", "G", 0x4FB3A9, listOf(listOf("gemini", "--acp")), null,
    "https://github.com/google-gemini/gemini-cli#readme", "https://github.com/google-gemini/gemini-cli/blob/main/docs/cli/acp-mode.md", CHECKED, null,
  ),
  AgentCatalogEntry(
    "copilot", "GitHub Copilot CLI", "P", 0xA571E6, listOf(listOf("copilot", "--acp", "--stdio")), null,
    "https://docs.github.com/en/copilot/how-tos/copilot-cli/set-up-copilot-cli/install-copilot-cli",
    "https://docs.github.com/en/copilot/reference/copilot-cli-reference/acp-server", CHECKED, null,
  ),
  AgentCatalogEntry(
    "grok", "Grok Build", "K", 0xD6AE58, emptyList(), null,
    "https://docs.grok.com/build/overview", "https://docs.grok.com/build/cli/headless-scripting", CHECKED, null,
  ),
  AgentCatalogEntry(
    "antigravity", "Antigravity", "A", 0xD571B5, listOf(listOf("agy", "acp")), listOf("agy", "acp", "--login"),
    "https://antigravity.google/docs/install?tab=cli", "https://antigravity.google/docs/cli/acp.md", CHECKED, null,
    usageCommand = "/usage", statusCommand = listOf("login", "--status"),
    // 2026-12-24, version 1.6.4 in its mode `default`: it asked before it made a file, and after a no there was none.
    askingUnproven = false,
  ),
)

/** Who makes the agent [agentId] and which account it needs; null for one that j3 does not help to install. */
fun makerLine(agentId: String): String? = if (agentId in MAKER_COMMANDS) versionWord("maker.$agentId") else null

/**
 * The maker's page of the plans of the agent [agentId]; null where j3 links none. Read on 2026-12-25, and read again for each
 * release as the install commands are. Antigravity's names a plan for nothing with a personal Google account; Claude Code is not in
 * the free plan of Claude; OpenAI's pages do not agree about Codex in the free plan, so that its line does not name one.
 */
fun makerPlans(agentId: String): String? = when (agentId) {
  "antigravity" -> "https://antigravity.google/pricing"
  "claude" -> "https://claude.com/pricing"
  "codex" -> "https://learn.chatgpt.com/docs/pricing"
  else -> null
}

private const val MARK_INK = 0x1E1F22L

/** The letter mark of [entry] as the board draws it: the letter in dark ink on the agent's colour. */
fun catalogMark(entry: AgentCatalogEntry): AgentMark = AgentMark(entry.mark, entry.colour.toLong(), MARK_INK)

/** What a row of the catalogue is in. */
sealed interface AgentRowState {
  /** The program is not on `PATH`. */
  data object NotInstalled : AgentRowState

  /** The program that the user located at [path] is gone. */
  data class LocatedGone(val path: String) : AgentRowState

  /** The program is there; whether it is signed in was not found out (or it was not asked yet). */
  data class Found(val version: String?) : AgentRowState

  data object NeedsSignIn : AgentRowState

  data class Ready(val version: String?) : AgentRowState

  data class TooOld(val version: String, val min: String) : AgentRowState

  /** The program is there and did not answer as an agent does. [reason] is for a log's reader; the row does not show it. */
  data class Failed(val reason: String) : AgentRowState

  /** The program is there and its help names no ACP mode, which the vendor's page names: an update adds it. [version] is the installed one, when it printed one. */
  data class NoAcpMode(val version: String?) : AgentRowState

  /** The program is there and its `--help` did not answer, or not in time: whether it has an ACP mode is not known. [version] is the installed one, when it printed one. */
  data class HelpCheckFailed(val version: String?) : AgentRowState

  /** No command is confirmed for the agent; [checkedOn] is the day the vendor's pages were read. */
  data class NotSupported(val checkedOn: String) : AgentRowState
}

private fun version(word: String?): String? = word?.takeIf { it.length <= 40 && VERSION.matches(it) }

/**
 * The state of [entry]'s row from where its program was found ([path]; null when it was not) and what the
 * handshake said ([probe]; null while it was not asked). An entry without a command is not supported, wherever a
 * program of its name lies. A program that is too old says so before anything of the sign-in. Of the version
 * only a word that is one is kept.
 */
fun catalogState(entry: AgentCatalogEntry, path: String?, probe: AgentState?): AgentRowState {
  if (entry.commands.isEmpty() && !entry.builtIn) return AgentRowState.NotSupported(entry.checkedOn)
  if (path == null) return AgentRowState.NotInstalled
  if (probe == null) return AgentRowState.Found(null)
  // The program is there, and its help names no ACP mode: it was never started as an agent.
  if (probe.found && probe.detail == NO_ACP_MODE) return AgentRowState.NoAcpMode(version(probe.version))
  // Its help did not answer: whether it has an ACP mode is not known, and the row says the check failed.
  if (probe.found && probe.detail == HELP_CHECK_FAILED) return AgentRowState.HelpCheckFailed(version(probe.version))
  if (!probe.found) return AgentRowState.Failed(probe.detail)
  val version = version(probe.version)
  val min = entry.minVersion
  if (version != null && min != null && !accepted(version, min)) return AgentRowState.TooOld(version, min)
  return when (probe.signedIn) {
    true -> AgentRowState.Ready(version)
    false -> AgentRowState.NeedsSignIn
    null -> AgentRowState.Found(version)
  }
}

private const val NOT_AN_AGENT = "Did not answer as an agent does"

/**
 * The words of a row, as the Agents board writes them: `Ready · 2.1.4 · signed in`, `Needs sign-in`, `Too old:
 * 0.3.1, needs 0.4`, `Not found on PATH`, `Did not answer as an agent does`, `Not supported yet: has no ACP mode ·
 * checked 2026-12-01`. A program that failed gets that one sentence whatever it said; a version is shown only
 * when it is a version. [home] is the user's folder, written `~` in the path of a program that is gone.
 */
fun rowWords(state: AgentRowState, name: String = "the agent", home: String = ""): String = when (state) {
  is AgentRowState.Ready -> listOfNotNull("Ready", version(state.version), SIGNED_IN).joinToString(" · ")
  // The Update board writes a program that answered as an agent `Ready`, its sign-in not checked.
  is AgentRowState.Found -> listOfNotNull("Ready", version(state.version), SIGN_IN_UNCHECKED).joinToString(" · ")
  AgentRowState.NeedsSignIn -> "Needs sign-in"
  is AgentRowState.TooOld -> "Too old" + (version(state.version)?.let { ": $it" } ?: "") + (version(state.min)?.let { ", needs $it" } ?: "")
  AgentRowState.NotInstalled -> "Not found on PATH"
  is AgentRowState.LocatedGone -> "Not found at " + j3.settings.shortPath(state.path, home)
  is AgentRowState.Failed -> NOT_AN_AGENT
  is AgentRowState.NoAcpMode -> "Installed " + (version(state.version) ?: "version") + " has no ACP mode · an update of " + lineOf(name.take(400), 60) + " adds it"
  is AgentRowState.NotSupported -> "Not supported yet: has no ACP mode · checked " + lineOf(state.checkedOn.take(40), 10)
  is AgentRowState.HelpCheckFailed -> "Installed " + (version(state.version) ?: "version") + " · the check of its help failed"
}

/** The colour of a row's words: green, amber, dim or red. */
enum class RowTone { GOOD, ATTENTION, DIM, BAD }

fun rowTone(state: AgentRowState): RowTone = when (state) {
  is AgentRowState.Ready, is AgentRowState.Found -> RowTone.GOOD
  AgentRowState.NeedsSignIn, is AgentRowState.TooOld, is AgentRowState.NoAcpMode -> RowTone.ATTENTION
  AgentRowState.NotInstalled, is AgentRowState.LocatedGone, is AgentRowState.NotSupported -> RowTone.DIM
  is AgentRowState.Failed, is AgentRowState.HelpCheckFailed -> RowTone.BAD
}

/** What a row offers; a [link] is drawn as a link (it opens the vendor's page), the others as buttons. */
enum class RowControl(val label: String, val link: Boolean) {
  CONFIGURE("Configure", false), SIGN_IN("Sign in in terminal", false), UPDATE("How to update", true),
  LOCATE("Locate…", false), INSTALL("How to install", true), RETRY("Try again", false),
}

/** The controls of a row in [state]. `Sign in in terminal` only when a sign-in command is confirmed for the agent ([canSignIn]). */
fun rowControls(state: AgentRowState, canSignIn: Boolean): List<RowControl> = when (state) {
  is AgentRowState.Ready, is AgentRowState.Found -> listOf(RowControl.CONFIGURE)
  AgentRowState.NeedsSignIn -> if (canSignIn) listOf(RowControl.SIGN_IN) else emptyList()
  is AgentRowState.TooOld, is AgentRowState.NoAcpMode -> listOf(RowControl.UPDATE)
  AgentRowState.NotInstalled, is AgentRowState.LocatedGone -> listOf(RowControl.LOCATE, RowControl.INSTALL)
  is AgentRowState.Failed, is AgentRowState.HelpCheckFailed -> listOf(RowControl.RETRY)
  is AgentRowState.NotSupported -> emptyList()
}

const val SHOW_IN_PICKERS: String = "Show in pickers"
const val MORE_AGENTS: String = "More agents…"

/** Whether [entry]'s row has the `Show in pickers` switch: only an agent that could run. */
fun hasSwitch(entry: AgentCatalogEntry): Boolean = entry.builtIn || entry.commands.isNotEmpty()

/**
 * The catalogue's entry that an agent the user added stands for: its command is one of the entry's, word for
 * word, the program by its file's name. Such an agent is kept and shown once, under the built-in's name. Null for
 * any other command, one more word included.
 */
fun asBuiltIn(custom: CustomAgent, catalog: List<AgentCatalogEntry>): AgentCatalogEntry? {
  val program = custom.command.firstOrNull()?.substringAfterLast('/') ?: return null
  if (program.isEmpty()) return null
  val command = listOf(program) + custom.command.drop(1)
  return catalog.firstOrNull { entry -> entry.commands.any { it == command } }
}

private fun runs(state: AgentRowState?): Boolean = state is AgentRowState.Ready || state is AgentRowState.Found

/**
 * The agents of a picker: those that can run now (ready, or found with the sign-in not checked) and are [shown],
 * in the catalogue's [order]; and whether `More agents…` is drawn under them: only when an agent exists that is
 * not in the list.
 */
fun pickerAgents(states: Map<String, AgentRowState>, shown: Set<String>, order: List<String>): Pair<List<String>, Boolean> {
  val ids = order.distinct()
  val listed = ids.filter { it in shown && runs(states[it]) }
  return listed to (listed.size < ids.size)
}

/** What stands beside `More agents…`: `1 needs sign-in`, `2 need sign-in`; null when none does. */
fun moreAgentsHint(states: Map<String, AgentRowState>): String? = when (val count = states.values.count { it == AgentRowState.NeedsSignIn }) {
  0 -> null
  1 -> "1 needs sign-in"
  else -> "$count need sign-in"
}

/** The notice in a thread of an agent that cannot take a session up again, after a restart. */
fun cannotResumeNotice(agent: String): String = lineOf(agent.take(400), 100) + " cannot resume a session; the next message starts a fresh one."

/** What a check says of a program that is there and whose `--help` did not answer, or not in time. */
const val HELP_CHECK_FAILED: String = "its help did not answer"

/** What a check says of a program that is there and whose `--help` names no ACP mode ([offersAcp]). */
const val NO_ACP_MODE: String = "has no ACP mode"

/**
 * Whether [help], what [helpArgv] of [command] printed (`agy acp --help`, as the vendor's page checks it), offers
 * the agent protocol: the words of the command after the program stand in it after the program's name, as a usage
 * line names them (`agy acp`), and each flag starts a line of its own, as a list of flags has it (`  --acp  …`,
 * `  -a, --acp  …`). Case counts. A help that only mentions them (`Unknown command: acp`, `ACP mode`) does not.
 * False for no help and for a command of one word. A program whose help does not offer it is never started with
 * the command: an older one can take an unknown word for a prompt.
 */
fun offersAcp(command: List<String>, help: String?): Boolean {
  val rest = command.drop(1)
  if (help == null || rest.isEmpty()) return false
  val program = command.first().substringAfterLast('/')
  val words = rest.filter { !it.startsWith("-") }
  val flags = rest.filter { it.startsWith("-") }
  val lines = help.lines()
  val phrase = (listOf(program) + words).joinToString(" ")
  val named = words.isEmpty() || lines.any { line -> Regex("(^|\\s)" + Regex.escape(phrase) + "(\\s|$)").containsMatchIn(line) }
  fun listed(flag: String) = lines.any { line ->
    val text = line.trimStart()
    text.startsWith("$flag ") || text == flag || text.startsWith("$flag,") || text.startsWith("$flag=") || Regex("^-\\w, " + Regex.escape(flag) + "(\\s|,|=|$)").containsMatchIn(text)
  }
  return named && flags.all(::listed)
}

/**
 * The argv that asks [command] for its help: a command of flags alone asks its program (`gemini --help`), which
 * lists them; one with a word asks that word (`agy acp --help`). Never the command itself without `--help`.
 */
fun helpArgv(command: List<String>): List<String> =
  if (command.drop(1).all { it.startsWith("-") }) listOf(command.first(), "--help") else command.takeWhile { !it.startsWith("-") } + "--help"

/** What a thread says when its agent started anew after a restart and did not take its session up again. */
const val RESTARTED_NOTICE: String = "The agent was restarted and does not remember the earlier messages in this thread."

/**
 * The notice of [RESTARTED_NOTICE]'s moment for the agent [agentId] named [name]. When [canResume] is known (the same
 * fact used by restart checks), it decides the wording; when unknown (null), a catalogue agent's says it cannot resume.
 */
fun restartNotice(agentId: String, name: String, canResume: Boolean? = null): String = when (canResume) {
  true -> RESTARTED_NOTICE
  false -> cannotResumeNotice(name)
  null -> if (AGENT_CATALOG.any { it.id == agentId && !it.builtIn }) cannotResumeNotice(name) else RESTARTED_NOTICE
}

/**
 * [entry] as an agent j3 can start, as Codex is: its installed program is found by [programs] at each check and each
 * start, checked by a handshake after its `--help` names its ACP words ([offersAcp]), and started with its first
 * command as an agent the user added is (no shell, the modes learned from its session). It is j3's agent, not
 * the user's: it has no [AgentDefinition.custom]. Null for an entry without a command and for a built-in agent,
 * which has j3's own definition.
 */
fun catalogDefinition(entry: AgentCatalogEntry, programs: () -> AgentProgramFinder = { AgentPrograms.finder }): AgentDefinition? {
  val command = entry.commands.firstOrNull()
  if (entry.builtIn || command.isNullOrEmpty()) return null
  suspend fun offered(argv: List<String>, env: Map<String, String>) = AgentProbe().helpOf(argv, env)?.let { offersAcp(command, it) }
  // The program as it was found: some start another one by the name they are called with.
  fun argv(ready: ReadyProgram) = listOf(ready.program.path) + command.drop(1)
  return AgentDefinition(
    entry.id, entry.name, usageCommand = entry.usageCommand, learnsModes = true, askingUnproven = entry.askingUnproven,
    probe = ProbeWay.Handshake(
      SIGN_IN_NOT_CHECKED,
      { held -> programs().ready(entry.id, held, again = false).let { ProbeStart(it.env, argv(it)) } },
      offers = { env, argv -> offered(argv, env) },
      status = entry.statusCommand?.let { statusArgs ->
        { env, argv -> AgentProbe().statusOf(listOf(argv.first()) + statusArgs, env) }
      },
    ),
  ) { scope ->
    val process = ProcessAgentConnection(scope) { _, _ ->
      val ready = programs().ready(entry.id)
      // Looked for, and started, with whole folders only on its PATH: never from the thread's folder.
      val env = withWholePath(ready.env)
      // A thread starts it only when its help names its ACP words, as a check does: never with words it could take for a prompt.
      when (offered(argv(ready), env)) {
        null -> throw AgentStartProblem("Could not start ${entry.name}: ${entry.name} did not answer when asked for its help. Try again.")
        false -> throw AgentStartProblem("Could not start ${entry.name}: ${entry.name} has no ACP mode in this version. Update it, then try again.")
        true -> AgentLaunch(argv(ready), env, ready.version)
      }
    }
    customStartLimit(process, entry.name)
  }
}
