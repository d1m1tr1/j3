package j3.welcome

import j3.agents.Readiness
import j3.agents.ReadyState

const val WELCOME_TITLE = "Welcome to j3"
const val WELCOME_TEXT = "j3 runs the coding agents you already have. It uses their sign-ins and never sees your keys."
const val WELCOME_FOOT = "Shown once, and again with “Show Welcome Page” in Search. “Sign in…” opens a terminal with the agent’s own sign-in command."
const val CUSTOM_AGENT_LINE = "Any program that speaks ACP"
const val NO_THREAD_OPEN = "Open a thread from the list, or start a new one."

/**
 * Whether the welcome page shows. It shows by itself only once the settings were read ([loaded]), while j3 has
 * no thread and the page was never left ([welcomed]). [forced]: the user asked for it from the settings.
 */
fun welcomeShown(loaded: Boolean, welcomed: Boolean, threads: Int, forced: Boolean): Boolean = forced || (loaded && !welcomed && threads == 0)

/** How an agent signs in: the command of the agent's own program that j3 types into a terminal, and what to do there. */
data class SignIn(val command: String, val note: String)

/** The sign-in of the agents j3 brings. j3 has none of its own, and knows none for an agent the user added. */
fun signInOf(agentId: String): SignIn? = when (agentId) {
  "claude" -> SignIn("claude", "Claude Code starts in the terminal. Type /login there.")
  "codex" -> SignIn("codex login", "Codex signs in from the terminal.")
  "antigravity" -> SignIn("agy acp --login", "Antigravity signs in from the terminal.")
  else -> null
}

/**
 * The line typed into the terminal for [signIn]: the agent's own command, started as the program the user
 * [located] for the agent when that is a program that is there ([exists]), written as one word of the shell.
 */
fun signInLine(signIn: SignIn, located: String?, exists: (String) -> Boolean = { j3.settings.programProblem(it) == null }): String {
  if (located == null || !exists(located)) return signIn.command
  // The first word of the command is the program: the located one stands in its place, in quotes no path can end.
  val rest = signIn.command.substringAfter(' ', "")
  return "'" + located.replace("'", "'\\''") + "'" + if (rest.isEmpty()) "" else " $rest"
}

enum class WelcomeAction(val label: String) { SIGN_IN("Sign in…"), USE("Use"), INSTALL("How to install"), UPDATE("How to update"),
  /** Runs the update of the program itself. */
  RUN_UPDATE(j3.agents.UPDATE_LABEL) }

/**
 * What the row of an agent offers, by what is known of it ([ready]). Nothing while the agent is checked. Signing in is
 * offered for an agent that was found and did not say that it is signed in. "Use" makes the agent the one new threads
 * start with.
 */
fun welcomeActions(agentId: String, ready: Readiness?): List<WelcomeAction> {
  val page = j3.settings.installPage(agentId) != null
  return when (ready?.state) {
    null, ReadyState.NOT_CHECKED -> emptyList()
    // An agent that is not on this machine cannot be used yet: its vendor's page says how to install it.
    ReadyState.NOT_INSTALLED, ReadyState.LOCATED_GONE -> listOfNotNull(WelcomeAction.INSTALL.takeIf { page })
    ReadyState.TOO_OLD -> listOfNotNull(WelcomeAction.UPDATE.takeIf { page })
    ReadyState.CHECKED -> {
      val state = ready.check
      // A program that did not answer as an agent does cannot be used or signed in to from here: its row says why.
      if (state != null && (j3.agents.handshakeFailed(state) || (!state.found && ready.found != null))) return emptyList()
      val signIn = state?.found != false && state?.signedIn != true && signInOf(agentId) != null
      listOfNotNull(WelcomeAction.SIGN_IN.takeIf { signIn }, WelcomeAction.USE)
    }
  }
}

/** The agents of the welcome page: the user's own programs. The agent that plays recorded turns is not one. */
fun welcomeAgents(all: List<Pair<String, String>>): List<Pair<String, String>> = all.filter { it.first != "replay" }

/** An installed agent on the welcome page: its [row], what it [offers], and its switch in the pickers (null while j3 looks). [used]: new threads start with it. */
internal data class WelcomeInstalled(val row: j3.settings.WelcomeAgentRow, val offers: List<WelcomeAction>, val switch: j3.settings.PickerSwitch?, val used: Boolean,
                                     /** What `Update` in it is for. */
                                     val update: j3.settings.UpdateOffer? = null)

/** An agent that is not there: who makes it and which account it needs. [installs]: j3 can help to install it. [plans]: the maker's page of its plans. */
internal data class WelcomeOther(val id: String, val name: String, val line: String, val installs: Boolean, val plans: String? = null)

/** The agents of the welcome page (board V10). [looking]: j3 still looks for some, [more] of them have no row yet. */
internal data class WelcomeAgents(val installed: List<WelcomeInstalled>, val others: List<WelcomeOther>, val looking: Boolean = false, val more: Int = 0) {
  val none: Boolean get() = installed.isEmpty() && !looking
}

/**
 * The agents [all] (id and name) in their groups by what is known of each ([ready]). [chosen] is the agent that the user chose
 * for new threads; with none it is the first accepted one that is on. [hidden] are the agents that the user turned off.
 */
internal fun welcomeGroups(all: List<Pair<String, String>>, ready: Map<String, Readiness>, hidden: Set<String>, chosen: String?, installs: (String) -> Boolean): WelcomeAgents {
  val used = chosen ?: j3.ui.chat.firstAccepted(all.map { it.first }, ready, hidden)
  // Its program is found, and whether it is an agent is still asked.
  fun unknown(id: String) = ready[id].let { it == null || it.state == ReadyState.NOT_CHECKED || (it.state == ReadyState.CHECKED && it.check == null) }
  fun missing(id: String) = ready[id]?.state.let { it == ReadyState.NOT_INSTALLED || it == ReadyState.LOCATED_GONE }
  val open = all.count { unknown(it.first) }
  val installed = all.filter { !missing(it.first) && !unknown(it.first) }.map { (id, name) ->
    val known = ready.getValue(id)
    val old = known.state == ReadyState.TOO_OLD
    val runs = !old && j3.settings.canStart(known) && known.check?.let { j3.agents.handshakeFailed(it) } != true
    val on = runs && id !in hidden
    val offers = if (old && j3.settings.canUpdate(known)) listOf(WelcomeAction.RUN_UPDATE) else welcomeActions(id, known).filter { it != WelcomeAction.USE || on }
    WelcomeInstalled(
      j3.settings.welcomeAgentRow(id, name, known), offers, j3.settings.PickerSwitch(on, runs, if (old) j3.agents.versionWord("switch.updateFirst", name) else null),
      used = id == used, update = j3.settings.updateOf(id, name, known),
    )
  }
  // Two rows say enough of a look that takes a moment.
  val checking = all.filter { unknown(it.first) }.take((LOOKING_ROWS - installed.size).coerceAtLeast(0)).map { (id, name) ->
    WelcomeInstalled(j3.settings.welcomeAgentRow(id, name, null), emptyList(), switch = null, used = false)
  }
  if (open > 0) return WelcomeAgents(installed + checking, emptyList(), looking = true, more = open - checking.size)
  val others = all.filter { missing(it.first) }.map { (id, name) -> WelcomeOther(id, name, j3.agents.makerLine(id).orEmpty(), installs(id), j3.agents.makerPlans(id)) }
  return WelcomeAgents(installed, others.sortedBy { it.name.lowercase() })
}

/** How many rows stand on the page while j3 looks for the agents. */
private const val LOOKING_ROWS = 2
