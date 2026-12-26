package j3.settings

import j3.agents.AgentState
import j3.agents.ReadyState
import j3.agents.agentStateLine
import j3.agents.customAgentId
import j3.agents.customAgentProblem
import j3.agents.parseCommandLine
import j3.permissions.PermissionMode
import j3.permissions.label
import j3.threads.J3Thread
import j3.worktrees.worktreesRoot

/**
 * What a settings page shows and edits. Nothing is stored until [apply]. [read] gives what is stored and [write]
 * stores it.
 *
 * A change is a difference from what the page showed, not from what is stored now. The settings file can be read
 * after the page opened, and a page that still shows the defaults must not write them over the file.
 */
class PageModel<T>(private val read: () -> T, private val ready: () -> Boolean = { true }, private val write: (T) -> Unit) {
  /** What the page showed before the user changed anything. */
  var shown: T = read()
    private set

  private var held: T = shown

  /**
   * What the page holds now. No change is taken before the settings were read ([ready]): the page then shows the
   * defaults, and a change to them would be written over what the file holds.
   */
  var edited: T
    get() = held
    set(value) {
      if (ready()) held = value
    }

  val isModified: Boolean get() = held != shown

  fun apply() {
    if (isModified) write(held)
    shown = held
  }

  fun reset() {
    shown = read()
    held = shown
  }

  /** Takes what is stored now, unless the user changed something on the page. True when the page changed. */
  fun follow(): Boolean {
    if (isModified) return false
    val stored = read()
    if (stored == shown) return false
    shown = stored
    held = stored
    return true
  }

  /** Takes what is stored now also under the edits of the page: [edits] puts them on it. True when the page changed. */
  fun rebase(edits: (stored: T, opened: T, held: T) -> T): Boolean {
    val stored = read()
    val now = edits(stored, shown, held)
    if (stored == shown && now == held) return false
    shown = stored
    held = now
    return true
  }
}

/** One entry of a list to pick from. */
data class Choice<T>(val value: T, val label: String) {
  override fun toString(): String = label
}

const val AS_LAST_THREAD = "As the last thread"
const val AGENTS_OWN = "The agent's own"

/** The agents a new thread can start with: no choice first. An agent that is chosen and no longer set up stays in the list, and says so. */
fun agentChoices(agents: List<Pair<String, String>>, chosen: String?): List<Choice<String?>> {
  val known = agents.map { Choice<String?>(it.first, it.second) }
  val gone = if (chosen != null && agents.none { it.first == chosen }) listOf(Choice<String?>(chosen, "$chosen (not set up)")) else emptyList()
  return listOf(Choice<String?>(null, AS_LAST_THREAD)) + known + gone
}

/**
 * What can be chosen for a setting of the agent [agentId] that only a session of the agent lists: its models or its
 * effort levels. j3 knows the ones that [threads] of the agent used ([used]), newest first. [chosen] stays in the list.
 */
fun usedChoices(threads: List<J3Thread>, agentId: String?, chosen: String?, used: (J3Thread) -> String?): List<Choice<String?>> {
  val own = Choice<String?>(null, AGENTS_OWN)
  if (agentId == null) return listOf(own)
  val ids = threads.filter { it.agentId == agentId }.sortedByDescending { it.createdAt }.mapNotNull(used)
  return listOf(own) + (listOfNotNull(chosen) + ids).distinct().map { Choice<String?>(it, it) }
}

/**
 * The permissions on offer for a new thread: those of the chosen agent, and every one while no agent is chosen.
 * [chosen] stays in the list. Plan is never one of them: it is where a thread starts ([START_IN_PLAN_SETTING]).
 */
fun modeChoices(agentModes: List<PermissionMode>?, chosen: PermissionMode): List<Choice<PermissionMode>> {
  val modes = agentModes ?: PermissionMode.entries
  return PermissionMode.entries.filter { it != PermissionMode.PLAN && (it in modes || it == chosen) }.map { Choice(it, it.label) }
}

/** The switch of Settings › Agents › New threads (board `DefaultMode`, section 2): a new thread starts in Plan mode. */
const val START_IN_PLAN_SETTING: String = "Start in Plan"

/** The line under [START_IN_PLAN_SETTING]. */
const val START_IN_PLAN_NOTE: String = "Only for an agent that has Plan; the mode above follows the plan."

/** Whether [START_IN_PLAN_SETTING] can be turned for an agent with the [modes] (null for no agent chosen): when it has a plan mode, or none is chosen. */
fun startInPlanOffered(modes: List<PermissionMode>?): Boolean = modes == null || PermissionMode.PLAN in modes

/** What the switch shows: [stored], unless the agent with the [modes] has no Plan, where a new thread does not start in it. */
fun startInPlanShown(stored: Boolean, modes: List<PermissionMode>?): Boolean = stored && startInPlanOffered(modes)

/** [defaults] as an older j3 stored them: a default mode Plan is the mode Supervised and a start in Plan mode. */
fun migrated(defaults: NewThreadDefaults): NewThreadDefaults = when {
  defaults.permissionMode == PermissionMode.PLAN -> defaults.copy(permissionMode = PermissionMode.SUPERVISED, startInPlan = true)
  // Supervised was the default before Auto, and every file kept it: one the user never chose is the default now.
  defaults.permissionMode == PermissionMode.SUPERVISED && !defaults.permissionModeChosen -> defaults.copy(permissionMode = PermissionMode.AUTO)
  else -> defaults
}

/**
 * The agent and model a new thread starts with, as one list: no choice first; then per agent the agent with its
 * own model (`Name`) and each model j3 saw a thread of that agent use, newest first (`Name · model`, the model as
 * the model picker names it: [modelLabel], else its id). A model of one thread alone is left out. The [chosen] pair
 * stays in the list, and says so for an agent that is no longer set up.
 */
fun agentModelChoices(
  agents: List<Pair<String, String>>, threads: List<J3Thread>, chosen: Pair<String?, String?>,
  modelLabel: (agentId: String, modelId: String) -> String? = { _, _ -> null },
): List<Choice<Pair<String?, String?>>> {
  val out = ArrayList<Choice<Pair<String?, String?>>>()
  out += Choice(null to null, AS_LAST_THREAD)
  for ((id, name) in agents) {
    out += Choice(id to null, name)
    val used = threads.filter { it.agentId == id && !it.modelUnlisted }.sortedByDescending { it.createdAt }.mapNotNull { it.modelId }
    val models = (used + listOfNotNull(chosen.second.takeIf { chosen.first == id })).distinct()
    for (model in models) out += Choice(id to model, "$name · ${modelLabel(id, model) ?: model}")
  }
  val agent = chosen.first
  if (agent != null && agents.none { it.first == agent }) {
    out += Choice(chosen, listOfNotNull(agent, chosen.second).joinToString(" · ") + " (not set up)")
  }
  return out
}

val WORKTREE_CHOICES: List<Choice<Boolean?>> = listOf(
  Choice(null, "As the last thread of the project"), Choice(true, "New worktree"), Choice(false, "The project's checkout"),
)

/**
 * [defaults] with another agent. The model and the effort are the agent's own ids and do not go to another agent.
 * A mode the new agent does not have ([modes]; null for no agent chosen) gives Supervised, and a start in Plan mode
 * goes only to an agent that has one.
 */
fun withAgent(defaults: NewThreadDefaults, agentId: String?, modes: List<PermissionMode>?): NewThreadDefaults {
  if (agentId == defaults.agentId) return defaults
  // The mode stays as the user chose it: a new thread of an agent without it starts as [j3.ui.chat.newThreadDefaults] says.
  val mode = defaults.permissionMode
  // An agent without a plan mode cannot start in one.
  val plan = defaults.startInPlan && (modes == null || PermissionMode.PLAN in modes)
  return defaults.copy(agentId = agentId, modelId = null, effortId = null, permissionMode = mode, startInPlan = plan)
}

/** Why [text] cannot be the folder worktrees are made in; null when it can, and for no text: the folder in j3's home. */
fun rootProblem(text: String, windows: Boolean = j3.agents.ON_WINDOWS): String? {
  val trimmed = j3.pathForm(text.trim(), windows)
  if (trimmed.isEmpty()) return null
  if (!j3.isWholePath(trimmed, windows) && !trimmed.startsWith("~/")) return "Give the whole path of a folder, or one that starts with ~/."
  return try {
    java.nio.file.Path.of(trimmed)
    null
  }
  catch (_: java.nio.file.InvalidPathException) {
    "This is not a path."
  }
}

fun rootSetting(text: String): String? = text.trim().ifEmpty { null }

/** Where worktrees are made for what the field holds, as one line under the field. */
fun rootNote(text: String): String =
  if (rootProblem(text) != null) "New worktrees are made in ${worktreesRoot(null)} until this is a path."
  else "New worktrees are made in ${worktreesRoot(rootSetting(text))}. A worktree that exists stays where it is."

/** What j3 knows of an agent at this moment. */
sealed interface AgentCheck {
  data object Checking : AgentCheck
  data class Known(val state: AgentState) : AgentCheck
}

enum class AgentDot(val meaning: String) { READY("Ready"), ATTENTION("Needs sign-in"), OFF("Not found") }

/** An agent as a row of the welcome page. [note] says more about an agent that cannot be used. */
data class WelcomeAgentRow(val id: String, val name: String, val dot: AgentDot, val line: String, val note: String? = null)

/** The row of the agent [id] on the welcome page, by what is known of it ([ready]; null: nothing yet). */
fun welcomeAgentRow(id: String, name: String, ready: j3.agents.Readiness?): WelcomeAgentRow = when (ready?.state) {
  null, ReadyState.NOT_CHECKED -> WelcomeAgentRow(id, name, AgentDot.OFF, AGENT_CHECKING)
  // Nothing under it: the button says what can be done.
  ReadyState.NOT_INSTALLED, ReadyState.LOCATED_GONE -> WelcomeAgentRow(id, name, AgentDot.OFF, "Not installed")
  ReadyState.TOO_OLD -> WelcomeAgentRow(id, name, AgentDot.ATTENTION, j3.agents.rowWords(j3.agents.AgentRowState.TooOld(ready.version.orEmpty(), ready.minimum.orEmpty())))
  ReadyState.CHECKED -> {
    val state = ready.check ?: AgentState(true, null, null, j3.agents.SIGN_IN_NOT_CHECKED)
    val dot = when {
      !state.found || j3.agents.handshakeFailed(state) -> AgentDot.OFF
      state.signedIn == false -> AgentDot.ATTENTION
      else -> AgentDot.READY
    }
    when {
      // Its program is there: what could not be started is the way to it.
      !state.found && ready.found != null -> WelcomeAgentRow(id, name, dot, "Found · $ADAPTER_NOT_STARTED", state.detail.takeIf { it.isNotBlank() })
      // An adapter that is fetched later is nothing that the user has to know here.
      ready.found != null && !j3.agents.handshakeFailed(state) -> WelcomeAgentRow(id, name, dot, agentStateLine(state.copy(detail = ""), ready.version))
      else -> WelcomeAgentRow(id, name, dot, agentStateLine(state, ready.version), state.detail.takeIf { !state.found && it.isNotBlank() })
    }
  }
}

/** An agent as the Agents page lists it: its [id], its [name], and for an agent the user added its [command]. */
data class AgentShown(val id: String, val name: String, val command: List<String>? = null)

/** What the row of an agent that is part of j3 says. */
const val PART_OF_J3 = "Part of j3"

/**
 * An agent as a row of the Agents page (board `Settings`): its letter [mark], its [name], one [line] under it (in
 * the monospace face for a command: [mono]), its [status] at the right (null for none) and its [buttons].
 */
data class AgentRowView(
  val id: String, val name: String, val mark: AgentMark, val line: String, val status: AgentDot?, val buttons: List<AgentButton>, val mono: Boolean = false,
)

/**
 * The row of [agent] from what the handshake found ([check]) and, for an agent with a vendor's program
 * ([cliName]), what was found of that program ([cli]). `Checking…` until both are known. The vendor's program
 * gives the row of [agentRowFacts], an agent of the user's the one of [customRowFacts]; an agent that is part of
 * j3 is ready and has nothing to set up. [home] is the user's folder, written `~` in a path.
 */
fun agentRow(agent: AgentShown, check: AgentCheck?, cli: CliInfo?, home: String, after: SignedIn? = null): AgentRowView {
  val mark = agentMark(agent.id, agent.name)
  fun row(facts: AgentRowFacts, mono: Boolean = false) = AgentRowView(agent.id, agent.name, mark, facts.line, facts.status, facts.buttons, mono)
  val state = (check as? AgentCheck.Known)?.state ?: return row(agentRowFacts(null, null, home))
  val command = agent.command
  return when {
    // What is wrong with the program of an agent of the user's is j3's own sentence about it, not the program's.
    command != null -> row(customRowFacts(command, state.detail.takeIf { !state.found }), mono = state.found)
    cliName(agent.id) != null -> row(signInFacts(agentRowFacts(cli, state, home), agent.id, state, after))
    else -> row(AgentRowFacts(PART_OF_J3, AgentDot.READY, emptyList()))
  }
}

/**
 * [facts] with the sign-in in a terminal: offered on a row that is not signed in when the agent has a sign-in
 * command ([signInArgv]); after a sign-in tab closed ([after], the state before it), the row says what the
 * handshake says now ([afterSignIn]) and offers `Try again` while it is still not signed in.
 */
fun signInFacts(facts: AgentRowFacts, agentId: String, state: AgentState, after: SignedIn?): AgentRowFacts {
  if (!state.found) return facts
  val now = signedIn(state.signedIn)
  val line = if (after != null) facts.line.removeSuffix(signInPhrase(state).orEmpty()) + afterSignIn(after, now) else facts.line
  val offer = when {
    now != SignedIn.NO || signInArgv(agentId, null) == null -> null
    after != null && offersTryAgain(after, now) -> AgentButton.TRY_AGAIN
    else -> AgentButton.SIGN_IN
  }
  return facts.copy(line = line, buttons = listOfNotNull(offer) + facts.buttons)
}

/**
 * The agents the page lists: the built-in ones of [all] in their order, then the user's as the page holds them
 * ([held]), not as they are set up. One whose command is a catalogue agent's ([j3.agents.asBuiltIn]) is listed
 * once, as that agent: the catalogue's row stands for it.
 */
fun agentsShown(all: List<AgentShown>, held: List<CustomAgent>): List<AgentShown> =
  all.filter { it.command == null } + shownCustom(held).filter { (_, entry) -> j3.agents.mergedWith(entry) == null }
    .map { (id, entry) -> AgentShown(id, entry.name.trim(), entry.command) }

/**
 * The entries of [held] that are agents, each under the id it is set up with ([j3.agents.mergedAgents]): `custom:`
 * before its own id, so never a built-in agent's; of two with one id the first; none without an id, a name or a command.
 */
private fun shownCustom(held: List<CustomAgent>): List<Pair<String, CustomAgent>> {
  val taken = HashSet<String>()
  return held.mapNotNull { entry ->
    val own = entry.id.trim().removePrefix(CUSTOM_ID)
    if (own.isBlank() || entry.name.isBlank() || entry.command.isEmpty() || !taken.add(CUSTOM_ID + own)) null else (CUSTOM_ID + own) to entry
  }
}

private const val CUSTOM_ID = "custom:"

/** The entry among [held] that the row with the id [rowId] stands for ([agentsShown]); null for the row of a built-in agent. */
fun customOf(held: List<CustomAgent>, rowId: String): CustomAgent? = shownCustom(held).firstOrNull { it.first == rowId }?.second

/** The path of the program the user located for the agent [agentId] among [programs]; null for none. */
fun programOf(programs: List<AgentProgram>, agentId: String): String? = programs.firstOrNull { it.id == agentId }?.path

/** [programs] with [path] as the located program of [agentId]; with no path, or a blank one, without an entry for it. */
fun withProgramOf(programs: List<AgentProgram>, agentId: String, path: String?): List<AgentProgram> {
  val wanted = path?.trim()?.ifEmpty { null } ?: return programs.filterNot { it.id == agentId }
  val entry = AgentProgram(agentId, wanted)
  return if (programs.any { it.id == agentId }) programs.map { if (it.id == agentId) entry else it } else programs + entry
}

/**
 * What a page of the settings stores when it is applied: the programs [stored] now, with those agents changed that the
 * user changed on the page, from what it [opened] with to what it holds ([held]).
 */
fun editedPrograms(stored: List<AgentProgram>, opened: List<AgentProgram>, held: List<AgentProgram>): List<AgentProgram> =
  (opened + held).map { it.id }.distinct().filter { programOf(opened, it) != programOf(held, it) }.fold(stored) { now, id -> withProgramOf(now, id, programOf(held, id)) }

/** As [editedPrograms], for the agents of the user. One that the page added under an id that another window took meanwhile gets an id of its own. */
fun editedCustom(stored: List<CustomAgent>, opened: List<CustomAgent>, held: List<CustomAgent>): List<CustomAgent> {
  fun of(agents: List<CustomAgent>, id: String) = agents.firstOrNull { it.id == id }
  return (opened + held).map { it.id }.distinct().filter { of(opened, it) != of(held, it) }.fold(stored) { now, id ->
    val entry = of(held, id)
    when {
      entry == null -> now.filterNot { it.id == id }
      of(opened, id) == null && of(now, id).let { it != null && it != entry } -> now + entry.copy(id = customAgentId(entry.name, now.map { it.id }.toSet()))
      else -> editedAgents(now, entry)
    }
  }
}

/** What the form of a custom agent gives: the agent, or why it is not kept. */
sealed interface AgentEntry {
  data class Ok(val agent: CustomAgent) : AgentEntry
  data class Problem(val text: String) : AgentEntry
}

const val UNCLOSED_QUOTE = "The command line has a quote that is not closed."

/**
 * The agent for a [name] and a [commandLine] as the user typed them. [id] is the agent's own id when it is edited;
 * a new agent gets an id that none of [taken] has. Nothing is run and nothing is looked for.
 */
fun customAgentEntry(name: String, commandLine: String, taken: Set<String>, id: String? = null): AgentEntry {
  val command = parseCommandLine(commandLine) ?: return AgentEntry.Problem(UNCLOSED_QUOTE)
  customAgentProblem(name, command)?.let { return AgentEntry.Problem(it) }
  return AgentEntry.Ok(CustomAgent(id ?: customAgentId(name.trim(), taken), name.trim(), command))
}

private val BEFORE_QUOTE = Regex("(\\\\*)(\"|$)")

/** [command] as a line that [parseCommandLine] reads back as the same words. */
fun commandLineText(command: List<String>, windows: Boolean = j3.agents.ON_WINDOWS): String = command.joinToString(" ") { word ->
  if (word.isNotEmpty() && word.none { it.isWhitespace() || it in "'\"" || it == '\\' && !windows }) word
  // A backslash counts only before a double quote there: such a run is doubled, and so is one at the end.
  else if (windows) "\"" + word.replace(BEFORE_QUOTE) { "\\".repeat(it.groupValues[1].length * 2) + if (it.groupValues[2].isEmpty()) "" else "\\\"" } + "\""
  else "'" + word.replace("'", "'\\''") + "'"
}

/** The words of [commandLine] as they are handed to the system, one per line and numbered; null when it cannot be read. */
fun argumentLines(commandLine: String): List<String>? {
  val command = parseCommandLine(commandLine) ?: return null
  // A command that j3 takes to carry a key is not shown back: the reason is.
  if (j3.agents.carriesSecret(command)) return listOfNotNull(customAgentProblem("agent", command))
  return command.mapIndexed { n, word -> "${if (n == 0) "program" else "argument $n"}: $word" }
}

const val COMMAND_NOTE = "j3 stores this command as written. Do not put keys in it. The agent runs with the environment j3 was started with."

/** The warning for the [count] agents that were taken out of the settings. No agent is named: a name can hold the key. */
fun droppedAgentWarning(count: Int): String =
  if (count == 1) "An agent was removed: its command contained a key." else "$count agents were removed: their commands contained a key."

/** The custom agents as the page edits them. Nothing is stored until the page is applied. */
fun editedAgents(agents: List<CustomAgent>, entry: CustomAgent): List<CustomAgent> =
  if (agents.any { it.id == entry.id }) agents.map { if (it.id == entry.id) entry else it } else agents + entry

/**
 * The number of a build as j3 shows it. The platform writes the letters of a product before the number, and those
 * of this build are another product's.
 */
fun buildShown(build: String): String = build.replaceFirst(Regex("^[A-Za-z]+-"), "")

/** The lines of the About page: the [version] of j3 ([j3.J3Version]), and the [build] of the platform under it. */
fun aboutLines(version: String, build: String, home: String): List<Pair<String, String>> = listOf(
  // The platform's version stands in when j3's cannot be read. A build that was not packaged has none, only the places where one is filled in.
  "Version" to if ("__" in version) build else version,
  "Build" to build,
  "Data" to home,
  "Built on" to "IntelliJ Platform, Compose Multiplatform and Jewel (Apache License 2.0), Agent Client Protocol Kotlin SDK (Apache License 2.0).",
  "Agents" to "Claude Code and Codex are their makers' programs under their makers' terms. j3 starts them on this machine and is not part of them.",
)

/**
 * Whether the settings that are asked for are j3's own pages. They are in the j3 window ([workspace]), and when no
 * project is open: the platform then asks with no project ([none]) or with the one it keeps for defaults
 * ([default]). A folder opened as a project of its own gets the settings of the platform, also when its window asks
 * for the settings of new projects ([ordinaryInFront]: the window in front is such a folder's).
 */
fun showsJ3Settings(none: Boolean, default: Boolean, workspace: Boolean, ordinaryInFront: Boolean): Boolean =
  workspace || ((none || default) && !ordinaryInFront)

/**
 * The sections of j3's settings, in the order of the list (board `Settings`). A section is listed only when it
 * holds something real: the board's others come with the phase that gives them a setting.
 */
enum class SettingsPage(val id: String, val title: String) {
  AGENTS("j3.settings", "Agents"), WORKTREES("j3.settings.worktrees", "Worktrees"), QUICK_ACTIONS("j3.settings.actions", "Quick actions (j3.json)"), PERMISSIONS("j3.settings.permissions", "Permissions"),
  GIT("j3.settings.git", "Git and pull requests"), ARTIFACTS("j3.settings.artifacts", "Artifacts"),
  BROWSER("j3.settings.browser", "Browser"),
  NOTIFICATIONS("j3.settings.notifications", "Notifications"), KEYS("preferences.keymap", "Keymap"), APPEARANCE("preferences.lookFeel", "Appearance"),
  PLUGINS("j3.settings.plugins", "Plugins");

  companion object {
    /** Names a section had, or is also called by: what General held is on Agents now. */
    private val ALSO = mapOf("general" to AGENTS, "keys" to KEYS, "quick actions" to QUICK_ACTIONS, "actions" to QUICK_ACTIONS, "git" to GIT)

    /** The ids sections had before: a link or a palette row of an earlier run may carry one. */
    private val OLD_IDS = mapOf("j3.settings.agents" to AGENTS)

    /** The section a dev command or a link names: by its title, in any case, or by a name it had. Null for none: `about` is an action now. */
    fun named(name: String): SettingsPage? {
      val asked = name.trim()
      return entries.firstOrNull { it.title.equals(asked, ignoreCase = true) } ?: ALSO[asked.lowercase()]
    }

    /** The section with the id [id], or with an id it had before. */
    fun ofId(id: String): SettingsPage? = entries.firstOrNull { it.id == id } ?: OLD_IDS[id]
  }
}

/** The dim line beside a section's title; null for a section that has none. */
fun sectionLine(page: SettingsPage): String? = when (page) {
  SettingsPage.AGENTS -> "The CLIs j3 drives. Sign-in stays in each CLI."
  SettingsPage.QUICK_ACTIONS -> "What this project offers. Edit the file to change them."
  else -> null
}

/**
 * The sections a search for [query] leaves, in the list's order: all of them for a blank query; otherwise those
 * whose title, one of whose settings' names, or one of the words such a setting can be set to holds the query.
 */
fun sectionsFor(query: String, entries: List<SettingEntry>): List<SettingsPage> =
  sectionsFor(
    query, SettingsPage.entries.map { it to it.title },
    entries.filter { it.page != SettingsPage.AGENTS }.flatMap { entry ->
      (listOfNotNull(entry.label) + entry.words).map { entry.page to it }
    } + agentSearchWords(entries).map { SettingsPage.AGENTS to it.second },
  )

/** The words of the setting that lets a selection in a file go with the next message by itself. */
const val SELECTION_SETTING = "Selection in a file goes with the next message"


/** The modes a new thread can start in, as the tabs of Settings › Agents › New threads (board `DefaultMode`). */
val DEFAULT_MODE_TABS: List<PermissionMode> = listOf(PermissionMode.SUPERVISED, PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.AUTO, PermissionMode.FULL_ACCESS)

const val DEFAULT_MODE_NOTE: String = "Where the agent has no Auto of its own, a new thread starts in Auto-accept edits."

const val NEW_THREADS_HEAD: String = "New threads"
const val DEFAULT_MODE_SETTING: String = "Mode"
