package j3.agents

import j3.git.lineOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/*
 * Update an agent from Settings › Agents (board `AgentUpdate`), the pure parts. Each CLI updates itself with its own
 * command, `<program> update`, run in a terminal the user sees. j3 offers it only when the CLI's own help lists that
 * command. j3 downloads nothing itself, passes no flag, key or account, and does not look online for versions.
 */

const val UPDATE_LABEL: String = "Update"

private val COMMAND_LINE = Regex("^( {1,8}|\\t)([A-Za-z][\\w-]*(?:[|,] ?[A-Za-z][\\w-]*)*)( {2,}| \\[| <|\\s*$)")

/**
 * Whether [help], what `<program> --help` printed, lists an `update` command: a line of a list of commands, indented
 * by at most eight spaces, whose name (or one of its names split by `|` or `,`) is `update`, followed by two
 * spaces, its options or the end of the line. Prose, a flag and a longer word do not count.
 */
fun offersUpdate(help: String?): Boolean {
  if (help.isNullOrEmpty()) return false
  return help.lines().any { line ->
    val names = COMMAND_LINE.find(line)?.groupValues?.get(2) ?: return@any false
    names.split('|', ',').any { it.trim() == "update" }
  }
}

/** The argv of an update: the program as j3 found it, and the one word `update`. Never a flag, a key or an account. */
fun updateArgv(program: String): List<String> = listOf(program, "update")

/** The tooltip of `Update`: the command it runs, [program] as the row names it. */
fun updateTip(program: String): String = "Runs: " + lineOf(program.take(2_000), 300) + " update"

/** The title of the terminal of an update: `Update Antigravity`. */
fun updateTab(agentName: String): String = "Update " + lineOf(agentName.take(400), 80)

/** The row's words while the update runs. */
fun updatingWords(agentName: String): String = "Updating… · in the terminal «${updateTab(agentName)}»"

/** What a thread says while it waits for its agent's update before the agent starts. */
fun updatingNotice(agentName: String): String = "Updating " + lineOf(agentName.take(400), 80) + "…"

/**
 * The row's words once the terminal ended and the row was checked again: the version [before] the update, the one
 * [after] it, the [exit] code (null: not known) and [head], the first words of the row's state (`Ready`). A failed
 * exit says so whatever the version says. Null when the exit was 0 and no version is known after it: the row then
 * says what its check says.
 */
fun updateEndWords(before: String?, after: String?, exit: Int?, head: String): String? = when {
  exit == null -> "The update did not finish · see the terminal"
  exit != 0 -> "The update did not finish (exit $exit) · see the terminal"
  after == null -> null
  before == after -> "Already the newest it knows of · $after"
  before == null -> "Updated to $after · $head"
  else -> "Updated: $before → $after · $head"
}

/** The tooltip of `Update` while [count] threads of the agent [agentName] are working. */
fun updateWaitsTip(count: Int, agentName: String): String {
  val name = lineOf(agentName.take(400), 80)
  return if (count == 1) "1 $name thread is working. Update when it has finished, so no turn loses its agent midway."
  else "$count $name threads are working. Update when they have finished, so no turn loses its agent midway."
}

/** The agents whose update runs now. A thread of such an agent waits for the update's end before its agent starts. */
class AgentUpdateGate {
  private val running = MutableStateFlow<Set<String>>(emptySet())
  private val lock = Any()

  /** By agent, how many updates of it ended: a connection made before the last one runs the old program. */
  private val ended = java.util.concurrent.ConcurrentHashMap<String, Int>()

  /** By agent, how many threads are starting its program now ([admit]). */
  private val starting = HashMap<String, Int>()

  /** The agents whose update runs now. */
  val updating: StateFlow<Set<String>> = running

  fun begin(agentId: String) = synchronized(lock) { running.update { it + agentId } }

  /**
   * Begins the update of [agentId] unless one runs, a thread is starting its program, or [working] (asked under the
   * same lock as a thread's admission) says threads of it are working. False: nothing began.
   */
  fun tryBegin(agentId: String, working: () -> Int): Boolean = synchronized(lock) {
    if (agentId in running.value || (starting[agentId] ?: 0) > 0 || working() > 0) return false
    running.update { it + agentId }
    true
  }

  fun end(agentId: String) = synchronized(lock) {
    if (agentId in running.value) ended.merge(agentId, 1, Int::plus)
    running.update { it - agentId }
  }

  /** How many updates of [agentId] ended so far. */
  fun generation(agentId: String): Int = ended[agentId] ?: 0

  /**
   * Waits until no update of [agentId] runs ([waits] is told once, first, when one does), then notes a thread that
   * starts its program until [done] is called: no update begins meanwhile. [stop] ends the wait early: then it
   * returns false and nothing is noted.
   */
  suspend fun admit(agentId: String, waits: () -> Unit, stop: () -> Boolean = { false }): Boolean {
    var told = false
    while (true) {
      synchronized(lock) {
        if (agentId !in running.value) {
          starting.merge(agentId, 1, Int::plus)
          return true
        }
      }
      if (!told) {
        told = true
        waits()
      }
      if (stop()) return false
      kotlinx.coroutines.withTimeoutOrNull(200) { running.first { agentId !in it } }
    }
  }

  /** The thread that [admit] let through has started its program, or given up. */
  fun done(agentId: String) = synchronized(lock) {
    val left = (starting[agentId] ?: 0) - 1
    if (left > 0) starting[agentId] = left else starting.remove(agentId)
  }

  fun running(agentId: String): Boolean = agentId in running.value

  /** Returns when no update of [agentId] runs; [waits] is told once, first, when one does. */
  suspend fun awaitEnd(agentId: String, waits: () -> Unit) {
    if (!running(agentId)) return
    waits()
    running.first { agentId !in it }
  }
}

/** The app's one gate: Settings begins and ends an update on it, and a thread's start waits on it. */
val AGENT_UPDATES: AgentUpdateGate = AgentUpdateGate()

/** The tone of the result line of an update's window: green, red, amber, or the text's own colour. */
enum class OutcomeTone { GOOD, BAD, WARN, PLAIN }

/** The result of an update in words: the [line], the [more] under it, and its [tone]. */
data class Outcome(val line: String, val more: String, val tone: OutcomeTone)

/**
 * The result of the update of [name] in words (spec 2026-12-11, "The window"): from its [exit] code (null: not
 * known), the version [before] and [after] it (null: not read), and the version [wanted], the one its place named
 * before (null: none known, as with `Check for updates`). Never `up to date` unless the command ended well, the
 * version was read, did not change, and is the one wanted.
 */
fun updateOutcome(name: String, exit: Int?, before: String?, after: String?, wanted: String?): Outcome {
  val who = lineOf(name.take(400), 80)
  val why = "The text above says why."
  if (exit == null) return Outcome("The update did not finish.", why, OutcomeTone.BAD)
  if (exit != 0) return Outcome("The update did not finish (exit $exit).", why, OutcomeTone.BAD)
  val more = "Other messages above come from $who or its hooks, not from j3."
  if (after == null) return Outcome("The command ended, but j3 could not read the version of $who.", more, OutcomeTone.WARN)
  if (before == null) return Outcome("$who is now $after.", more, OutcomeTone.PLAIN)
  val change = compareVersions(after, before)
  if (change == null || change != 0) {
    return Outcome("$who is now $after (it was $before).", more, if (change != null && change > 0) OutcomeTone.GOOD else OutcomeTone.PLAIN)
  }
  val behind = wanted?.let { compareVersions(after, it) }
  return when {
    behind == 0 -> Outcome("$who is up to date ($after).", more, OutcomeTone.GOOD)
    behind != null && behind < 0 -> Outcome("The command ended, but $who is still $after, not $wanted.", more, OutcomeTone.WARN)
    else -> Outcome("$who is still $after. The text above says whether there was a newer one.", more, OutcomeTone.PLAIN)
  }
}

/**
 * The rows of facts over the terminal of an update, label and value, as the board `Updates` writes them: the
 * command, the program, the version now and the newest with its channel or place, the whole address, and who
 * downloads. Fixed when the window opens: they say what j3 knew then. Nothing of where the agent downloads from.
 */
fun updateFacts(name: String, program: String, home: String, before: String?, newest: j3.settings.Newest?): List<Pair<String, String>> {
  val who = lineOf(name.take(400), 80)
  val now = before ?: "not known"
  val place = newest?.place
  val wanted = newest?.version?.takeIf { place != null && !newest.failed }
  val version = when {
    wanted == null || place == null -> "$now · newest not known"
    before != null && (compareVersions(wanted, before) ?: 0) <= 0 -> "$now · " + (place.channel?.let { "${it.word} channel: $wanted" } ?: "${place.host}: $wanted")
    else -> "$now → $wanted · " + (place.channel?.let { "channel: ${it.word}" } ?: place.host)
  }
  return listOfNotNull(
    "Command" to lineOf(program.substringAfterLast('/').take(400), 80) + " update",
    "Program" to j3.settings.shortPath(program, home),
    "Version" to version,
    place?.takeIf { wanted != null }?.let { "Found at" to it.address },
    "Who downloads" to "$who itself. j3 starts the command and downloads nothing.",
  )
}
