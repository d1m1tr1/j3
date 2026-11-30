package j3.actions

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

private val RESOURCE_NAME = Regex("[A-Za-z0-9_.-]{1,64}")

/** Whether [name] can name a resource of a project: letters, digits, `_`, `.` and `-`, 64 at most. */
fun resourceName(name: String): Boolean = RESOURCE_NAME.matches(name)

const val RESOURCE_NAME_RULE = "letters, digits, _ . and -, 64 at most"

/** Why the command [script] does not run: it needs a name that [declared], the resources of the file, does not have. Null when it can run. */
fun needsProblem(script: ProjectScript, declared: List<String>): String? =
  script.needs.firstOrNull { it !in declared }?.let { "${script.name} needs \"$it\", which \"resources\" does not declare. The command does not run." }

/**
 * What a command that runs by itself when a worktree is made needs: the [name] of its script, the resources it
 * [needs], and the [problem] of a name that the file does not declare, with which it does not run.
 */
data class SetupNeed(val name: String, val needs: List<String>, val problem: String?)

/** What a `j3.json` says is run in a new worktree, from one reading of the file: the [commands] in file order, and what each needs ([needs], by command). */
data class SetupRead(val commands: List<String> = emptyList(), val needs: Map<String, SetupNeed> = emptyMap())

/**
 * What [file] says is run in a new worktree. A file with a problem (not read, not valid, too large) is not a file
 * with no commands: it throws, and who asked says that the commands could not be read.
 */
fun setupOf(file: ProjectActions): SetupRead = if (file.problem != null) throw java.io.IOException(file.problem) else file.setup

/** What a command of a new worktree is called where the holders are named, apart from the same script run by the user. */
fun setupCommandName(script: String): String = "$script (new worktree)"

/** What the thread says of a command of a new worktree whose wait for [name] the user ended with `Cancel`. */
fun setupSkipped(command: String, name: String): String = "Setup: $command — skipped: it waited for $name, and Cancel was pressed."

/** What came of asking for resources. */
sealed interface Grant {
  /** The thread has all it wanted: [held] says who holds what now. */
  data class Granted(val held: Map<String, String>) : Grant

  /** Nothing was given: [on] is held by the thread [holder]. */
  data class Waits(val on: String, val holder: String) : Grant
}

/**
 * Gives the resources [wanted] to [thread], when none of them is held by another thread: all of them or none.
 * [held] says which thread holds each resource. What the thread holds already is its own.
 */
fun grant(held: Map<String, String>, wanted: List<String>, thread: String): Grant {
  for (name in wanted) held[name]?.takeIf { it != thread }?.let { return Grant.Waits(name, it) }
  return Grant.Granted(held + wanted.distinct().associateWith { thread })
}

/**
 * The command [name] with [command] as the files say it now, with the resources its file declares: of the first of
 * [files] that can be read and names it so. [files] are the `j3.json` of the thread's folder and then of the main
 * checkout, null for a file that is not there. A file with a problem ends the search: nothing is run on a guess.
 * Null when no file names the command so: the file changed under the button that was pressed.
 */
fun scriptNow(files: List<ProjectActions?>, name: String, command: String): Pair<ProjectScript, List<String>>? {
  for (file in files) {
    if (file == null) continue
    if (file.problem != null) return null
    file.scripts.firstOrNull { it.name == name && it.command == command }?.let { return it to file.resources }
  }
  return null
}

/** What [ResourceHolders.ask] says: the command was started, or it waits for [on], which the thread [holder] has. */
sealed interface Asked {
  data object Started : Asked

  /** Asked as the only one of its name in its thread, and there is one already, running or waiting: this one neither starts nor waits. */
  data object Same : Asked
  data class Waiting(val on: String, val holder: String) : Asked
}

/** A resource the thread holds: its [name], the [command] that holds it, and for how long. */
data class HoldRow(val name: String, val command: String, val sinceMs: Long, val project: String = "")

/**
 * A [command] of the thread that waits for [name], which [holder] has for [sinceMs] with its [holderCommand].
 * [stopping] when the holder is gone and its command is still not, [RELEASE_LIMIT_MS] after it was told to stop.
 */
data class WaitRow(
  val name: String, val holder: String, val holderCommand: String, val sinceMs: Long, val command: String, val project: String = "", val stopping: Boolean = false,
  /** What the holder was called when it took the name; null when it did not say. */
  val holderTitle: String? = null,
)

/**
 * What the holder of [wait] is called in the line of who waits: its title now ([titleOf] gives the id of a thread
 * that is gone), else the title it had when it took the name. Never its id while a title is known.
 */
fun holderShown(wait: WaitRow, titleOf: (String) -> String): String = titleOf(wait.holder).takeIf { it != wait.holder } ?: wait.holderTitle ?: wait.holder

/**
 * What a resource that is not free is: held by a command that runs, or being released, when the thread of that
 * command settled or was deleted and its process is not gone yet. It is free when the process is gone.
 */
enum class HoldState { HELD, RELEASING }

/** After this long of a release the line of who waits says that the command is still stopping. It keeps waiting. */
const val RELEASE_LIMIT_MS = 10_000L

/** The line of a thread that waits for what is released for longer than [RELEASE_LIMIT_MS], around the name of the resource. */
fun stoppingWords(holderTitle: String): Pair<String, String> = "Waiting for " to " · still stopping in “$holderTitle”"

/** The thread [waiter] asked this thread to release [name], which the [command] of this thread holds for [sinceMs]. */
data class AskedRow(val name: String, val waiter: String, val command: String, val sinceMs: Long, val project: String = "")

/** What a thread has to do with the resources of its project. */
data class ThreadResources(val holds: List<HoldRow> = emptyList(), val waits: List<WaitRow> = emptyList(), val asked: List<AskedRow> = emptyList())

/** `45s`, `3m`, `2h`: for how long something is held. */
fun heldFor(ms: Long): String {
  val seconds = (ms / 1000).coerceAtLeast(0)
  return when {
    seconds < 60 -> "${seconds}s"
    seconds < 3_600 -> "${seconds / 60}m"
    else -> "${seconds / 3_600}h"
  }
}

/** The line of a thread that waits, around the name of the resource: `Waiting for ` and ` · held by “Fix paste” for 3m`. */
fun waitingWords(holderTitle: String, heldMs: Long): Pair<String, String> = "Waiting for " to " · held by “$holderTitle” for ${heldFor(heldMs)}"

/** The line of the holder after `Ask it to release`, around the name of the resource. */
fun askedWords(waiterTitle: String, command: String, heldMs: Long): Pair<String, String> = "“$waiterTitle” waits for " to " · held here by ▶ $command for ${heldFor(heldMs)}"

fun waitingNote(command: String): String = "The command ▶ $command starts by itself when it is free. j3 never takes it from the other thread."

/**
 * Who holds the resources of each project, in the memory of this app and nowhere else: when the app quits nothing
 * is held. A resource is held from the start of a command that needs it to the end of that command's process. When
 * its thread settles or is deleted the command is told to stop, and the resource is free when the process is gone
 * ([ended]): until then nobody else is given it. j3 only ever asks: [stop] is the press of the holder's own user.
 * Waiters are served in the order they asked. Safe to use from several threads at once.
 */
class ResourceHolders(private val now: () -> Long = System::currentTimeMillis) {
  private class Run(val thread: String, val command: String, val wanted: List<String>, val since: Long, val stop: () -> Unit, val title: String? = null) {
    /** When the thread of the command went and the command was told to stop; null while it is held as ever. */
    var releasingSince: Long? = null
  }
  private class Waiter(val thread: String, val command: String, val wanted: List<String>, val start: () -> Unit, val stop: () -> Unit, val cancelled: () -> Unit, val title: String? = null)

  /** A command that was given its resources and is to be started, outside the lock. */
  private class Start(val project: String, val thread: String, val command: String, val start: () -> Unit)

  /** Starts what was granted. A command that cannot start gives back what it was given, and the next in line is served. */
  private fun run(starts: List<Start>) {
    for (one in starts) {
      try {
        one.start()
      }
      catch (_: Exception) {
        ended(one.project, one.thread, one.command)
      }
    }
  }
  private class Project {
    val runs = ArrayList<Run>()
    val waiters = ArrayList<Waiter>()
    /** By resource: the thread that asked for its release. */
    val asked = LinkedHashMap<String, String>()
  }

  private val lock = Any()
  private val projects = HashMap<String, Project>()
  private val _revision = MutableStateFlow(0L)

  /** Goes up with every change: who draws from [view] looks again. */
  val revision: StateFlow<Long> = _revision

  private fun holderOf(project: Project, name: String): Run? = project.runs.firstOrNull { name in it.wanted }

  /** What stands in the way of [wanted] for [thread]: a resource and the run that holds it, or an earlier waiter that wants it. Null for nothing. Under the lock. */
  private fun blocked(project: Project, thread: String, wanted: List<String>, before: Int): Pair<String, String>? {
    for (name in wanted) holderOf(project, name)?.takeIf { it.thread != thread }?.let { return name to it.thread }
    for (waiter in project.waiters.take(before)) wanted.firstOrNull { it in waiter.wanted && waiter.thread != thread }?.let { return it to waiter.thread }
    return null
  }

  /**
   * The thread [thread] wants to run [command], which needs [wanted], in the project at [project] (its real path).
   * When all of it is free, [start] runs and the thread holds it until [ended]. Else the command waits, and [start]
   * runs when its turn comes. [stop] stops the command once it runs: only [stop] of this class calls it, and
   * [retainThreads] for a thread that is gone. The same command of the same thread asked again is the one asked before.
   * Without [wait] a command that cannot start is not put in the line: it is only told what stands in its way.
   * With [single] a command whose name its thread has already, running or waiting, is told so ([Asked.Same]): for a
   * caller that waits for [start] and must not take another's run for its own.
   * [cancelled] runs when the command is taken out of the line before its turn: by [cancel], or because its thread is gone.
   */
  fun ask(
    project: String, thread: String, command: String, wanted: List<String>, start: () -> Unit, stop: () -> Unit = {}, wait: Boolean = true, cancelled: () -> Unit = {}, single: Boolean = false,
    /** What [thread] is called now: kept with what it holds, for the line of who waits when the thread is gone. */
    title: String? = null,
  ): Asked {
    val answer: Asked
    synchronized(lock) {
      val of = projects.getOrPut(project) { Project() }
      if (of.runs.any { it.thread == thread && it.command == command }) return if (single) Asked.Same else Asked.Started
      val waiting = of.waiters.indexOfFirst { it.thread == thread && it.command == command }
      if (waiting >= 0 && single) return Asked.Same
      val names = wanted.distinct()
      val block = blocked(of, thread, names, if (waiting < 0) of.waiters.size else waiting)
      if (waiting >= 0) return block?.let { Asked.Waiting(it.first, it.second) } ?: Asked.Waiting(names.firstOrNull().orEmpty(), thread)
      if (block != null) {
        if (!wait) return Asked.Waiting(block.first, block.second)
        of.waiters += Waiter(thread, command, names, start, stop, cancelled, title)
        answer = Asked.Waiting(block.first, block.second)
      }
      else {
        of.runs += Run(thread, command, names, now(), stop, title)
        answer = Asked.Started
      }
    }
    _revision.update { it + 1 }
    if (answer == Asked.Started) run(listOf(Start(project, thread, command, start)))
    return answer
  }

  /** Serves the waiters of [of] whose turn it is, in the order they asked. Under the lock. What is returned is started outside it. */
  private fun serve(project: String, of: Project): List<Start> {
    val starts = ArrayList<Start>()
    var index = 0
    while (index < of.waiters.size) {
      val waiter = of.waiters[index]
      if (blocked(of, waiter.thread, waiter.wanted, index) == null) {
        of.waiters.removeAt(index)
        of.runs += Run(waiter.thread, waiter.command, waiter.wanted, now(), waiter.stop, waiter.title)
        starts += Start(project, waiter.thread, waiter.command, waiter.start)
      }
      else index++
    }
    of.asked.keys.removeAll { name -> of.waiters.none { name in it.wanted } || holderOf(of, name) == null }
    return starts
  }

  private fun change(project: String, how: (Project) -> List<Start>) {
    val after = synchronized(lock) { projects[project]?.let { how(it) }.orEmpty() }
    _revision.update { it + 1 }
    run(after)
  }

  /** The process of [command] of [thread] ended: what it held is free, and who waited for it is served. */
  fun ended(project: String, thread: String, command: String) = change(project) { of ->
    val run = of.runs.firstOrNull { it.thread == thread && it.command == command } ?: return@change emptyList()
    of.runs -= run
    run.wanted.forEach { of.asked.remove(it) }
    serve(project, of)
  }

  /**
   * The [command] of [thread] was told to stop and its process is not known to be gone: what it holds is being
   * released, and nobody is given it before [ended]. With [overdue] the time a stop may take has passed already,
   * and the line of who waits says so at once.
   */
  fun releasing(project: String, thread: String, command: String, overdue: Boolean = false) = change(project) { of ->
    val run = of.runs.firstOrNull { it.thread == thread && it.command == command } ?: return@change emptyList()
    val since = if (overdue) now() - RELEASE_LIMIT_MS else now()
    run.releasingSince = minOf(run.releasingSince ?: since, since)
    emptyList()
  }

  /** `Cancel`: the [command] of [thread] waits no longer, and is told so. A command that runs is not one that waits. */
  fun cancel(project: String, thread: String, command: String) {
    val gone = ArrayList<Waiter>()
    change(project) { of ->
      gone += of.waiters.filter { it.thread == thread && it.command == command }
      of.waiters.removeAll(gone.toSet())
      serve(project, of)
    }
    gone.forEach { runCatching { it.cancelled() } }
  }

  /** `Ask it to release`: the holder of what the [command] of [thread] waits for is told so. Nothing is stopped. */
  fun askRelease(project: String, thread: String, command: String) = change(project) { of ->
    val at = of.waiters.indexOfFirst { it.thread == thread && it.command == command }
    if (at >= 0) blocked(of, thread, of.waiters[at].wanted, at)?.takeIf { holderOf(of, it.first) != null }?.let { of.asked[it.first] = thread }
    emptyList()
  }

  /** `Not now`: the holder [thread] keeps [name], and the line about it goes. */
  fun notNow(project: String, thread: String, name: String) = change(project) { of ->
    if (holderOf(of, name)?.thread == thread) of.asked.remove(name)
    emptyList()
  }

  /** `Stop <command>`, pressed in the holder's own thread: its command is stopped. What it holds is free when its process has ended ([ended]). */
  fun stop(project: String, thread: String, command: String) {
    synchronized(lock) { projects[project]?.runs?.firstOrNull { it.thread == thread && it.command == command } }?.stop?.invoke()
  }

  /**
   * The threads that [alive] says no to are gone: settled or deleted. They wait for nothing. Their commands are told
   * to stop, once, and what they hold is being released: it is free when [ended] says that the process is gone.
   */
  fun retainThreads(alive: (String) -> Boolean) {
    val stops = ArrayList<() -> Unit>()
    val cancels = ArrayList<() -> Unit>()
    var gone = false
    val starts = synchronized(lock) {
      projects.entries.flatMap { (project, of) ->
        val dead = of.runs.filter { it.releasingSince == null && !alive(it.thread) }
        val waited = of.waiters.filter { !alive(it.thread) }
        if (dead.isEmpty() && waited.isEmpty()) return@flatMap emptyList()
        of.waiters.removeAll(waited.toSet())
        cancels += waited.map { it.cancelled }
        gone = true
        val at = now()
        dead.forEach { it.releasingSince = at }
        stops += dead.map { it.stop }
        of.asked.values.removeAll { !alive(it) }
        serve(project, of)
      }
    }
    if (!gone) return
    _revision.update { it + 1 }
    stops.forEach { runCatching { it() } }
    cancels.forEach { runCatching { it() } }
    run(starts)
  }

  /** What the resource [name] of [project] is: held, being released, or null for free. */
  fun stateOf(project: String, name: String): HoldState? = synchronized(lock) {
    projects[project]?.let { holderOf(it, name) }?.let { if (it.releasingSince == null) HoldState.HELD else HoldState.RELEASING }
  }

  /** Whether anything is held or waited for at all. */
  fun isEmpty(): Boolean = synchronized(lock) { projects.values.all { it.runs.isEmpty() && it.waiters.isEmpty() } }

  /** What [thread] holds, waits for, and was asked to release, in every project. */
  fun view(thread: String): ThreadResources = synchronized(lock) {
    val at = now()
    val holds = ArrayList<HoldRow>()
    val waits = ArrayList<WaitRow>()
    val asked = ArrayList<AskedRow>()
    for ((project, of) in projects) {
      for (run in of.runs) if (run.thread == thread) for (name in run.wanted) {
        holds += HoldRow(name, run.command, at - run.since, project)
        of.asked[name]?.let { asked += AskedRow(name, it, run.command, at - run.since, project) }
      }
      of.waiters.forEachIndexed { index, waiter ->
        if (waiter.thread != thread) return@forEachIndexed
        val block = blocked(of, thread, waiter.wanted, index) ?: return@forEachIndexed
        val holder = holderOf(of, block.first)
        val stopping = holder?.releasingSince?.let { at - it >= RELEASE_LIMIT_MS } == true
        waits += WaitRow(block.first, holder?.thread ?: block.second, holder?.command.orEmpty(), holder?.let { at - it.since } ?: 0, waiter.command, project, stopping, holder?.title)
      }
    }
    ThreadResources(holds, waits, asked)
  }

  companion object {
    /** The holders of this run of j3. */
    val shared = ResourceHolders()
  }
}

/** A chip of the cell `Needs`: the [name] from [x], and its cross from [crossX]. */
data class NeedsChip(val name: String, val x: Int, val width: Int, val crossX: Int)

/** Where the chips of a cell `Needs` and its `+ resource` stand. */
data class NeedsLayout(val chips: List<NeedsChip>, val addX: Int, val addWidth: Int)

const val NEEDS_ADD = "+ resource"
const val NEEDS_CROSS = 16
private const val NEEDS_GAP = 4

/** Lays the chips of [names] out in a row, each with its cross, and `+ resource` after them. [measure] gives the width of words. */
fun needsLayout(names: List<String>, measure: (String) -> Int): NeedsLayout {
  var x = 0
  val chips = names.map { name ->
    val words = measure(name)
    val width = 8 + words + NEEDS_GAP + NEEDS_CROSS + 4
    NeedsChip(name, x, width, x + 8 + words + NEEDS_GAP).also { x += width + NEEDS_GAP }
  }
  return NeedsLayout(chips, x, 8 + measure(NEEDS_ADD) + 8)
}

/** What a click at [x] in a cell `Needs` is on. */
sealed interface NeedsHit {
  data class Remove(val name: String) : NeedsHit
  data object Add : NeedsHit
  data object None : NeedsHit
}

fun needsHit(layout: NeedsLayout, x: Int): NeedsHit {
  layout.chips.firstOrNull { x >= it.crossX && x < it.crossX + NEEDS_CROSS }?.let { return NeedsHit.Remove(it.name) }
  return if (x >= layout.addX && x < layout.addX + layout.addWidth) NeedsHit.Add else NeedsHit.None
}
