package j3.sessions

import j3.agents.AgentEvent
import j3.agents.AgentProgramFinder
import j3.agents.AgentPrograms
import j3.agents.InstalledProgram
import j3.agents.Message
import j3.agents.agentTest
import j3.agents.fakeCli
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/* A thread of a fake Claude Code whose installed program is a file of the test (#90, Tasks 9 and 10). */

/** The installed program: a file in the home of the test, and the version that it says. */
internal class RestartProgram(private val dir: Path, home: Path) {
  @Volatile var version: String? = "2.1.352"
  val reads = AtomicInteger()
  @Volatile var now = 1_000L
  val finder = AgentProgramFinder({ mapOf("PATH" to "$dir") }, read = { _: InstalledProgram, _ -> reads.incrementAndGet(); version }, home = "$home", now = { now })
  init { put(version) }
  /** Another file, as an update in another terminal leaves it. */
  fun put(version: String?) {
    this.version = version
    fakeCli(dir, "claude", version ?: "none", exit = reads.get() % 100)
    Files.setLastModifiedTime(dir.resolve("claude"), java.nio.file.attribute.FileTime.fromMillis(1_700_000_000_000 + 1_000L * puts.incrementAndGet()))
  }
  private companion object { val puts = AtomicInteger() }
  fun remove() { Files.delete(dir.resolve("claude")) }
}

internal class RestartFixture(val store: ThreadStore, val id: String, val session: ThreadSession, val agents: SwitchAgents, val program: RestartProgram) {
  val thread get() = store.get(id)!!
  val made get() = agents.made.toList()
  val back = CopyOnWriteArrayList<String>()
  fun items() = store.transcript(id)
  fun notices() = items().filterIsInstance<TranscriptItem.Notice>().map { it.text }
  fun answers() = items().filterIsInstance<TranscriptItem.AgentMessage>().map { it.text }
  fun live() = session.liveWork.value.live
  suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
    try { while (!condition()) delay(5) }
    catch (e: TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. ${made.map { it.prompts }}, notices ${notices()}, live ${live()}, queue ${session.queued.value.map { it.text }}", e) }
  }
  suspend fun idle() = await("idle") { !session.busy }
  fun submit(text: String) { session.submit(Message(text), onNotStarted = { back += text }) }
  suspend fun says(text: String) { submit(text); idle() }
  /** What the connections that are made from now on are started with. */
  fun next(change: (SwitchAgents.Plan) -> Unit = {}) { agents.next = SwitchAgents.Plan().also { it.version = program.version; change(it) } }
}

/** An idle thread after one reply; [first] is what the agent does for it. */
internal suspend fun restartThread(scope: CoroutineScope, home: Path, first: List<AgentEvent> = emptyList(),
                                   /** Runs before the snapshot of each turn after the first one. */
                                   folders: (RestartFixture) -> Unit = {}, plan: (SwitchAgents.Plan) -> Unit = {}): RestartFixture {
  val program = RestartProgram(home.resolve("bin"), home)
  AgentPrograms.forTest = program.finder
  val agents = SwitchAgents("claude")
  val store = ThreadStore()
  val id = store.create("/tmp", "claude", null, "New thread").id
  var made: RestartFixture? = null
  val session = ThreadSession(id, store, agents.claude, scope, currentAgent = agents::byId, claudeConfig = { Path.of("/nonexistent-j3-test-config") },
                              checkpoints = { made?.let(folders); j3.checkpoints.Checkpoints(id, Path.of(it)) })
  session.agentsDoneWaitMs = 20
  val f = RestartFixture(store, id, session, agents, program)
  f.next {
    it.answer = { text -> (if (text == "first") first else emptyList()) + AgentEvent.MessageChunk("to $text") + AgentEvent.TurnEnded("end_turn") }
    plan(it)
  }
  f.says("first")
  f.session.awaitSnapshots()
  made = f
  return f
}

internal fun restartTest(body: suspend CoroutineScope.(scope: CoroutineScope, home: Path) -> Unit) = withTempHome { home ->
  try { agentTest { scope -> body(scope, home) } } finally { AgentPrograms.forTest = null }
}

internal suspend fun RestartFixture.updated(to: String = "2.1.357") {
  val hold = closeGate("claude")
  hold.read {
    // The file of a script stays as it is.
    program.version = to
    program.finder.versions.forget("claude")
    program.finder.installed("claude")
  }
  hold.end()
  next()
}
