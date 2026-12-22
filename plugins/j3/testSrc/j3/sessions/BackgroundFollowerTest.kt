package j3.sessions

import j3.agents.agentTest
import j3.threads.BackgroundState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.CopyOnWriteArrayList

class BackgroundFollowerTest {
  @TempDir lateinit var temp: Path

  private val task = "bii5195wh"

  /** Where the record is, by its real path. The file is not made here. */
  private fun recordPath(): Path = Files.createDirectories(temp.toRealPath().resolve("projects").resolve("p")).resolve("s.jsonl")

  private fun add(file: Path, text: String) {
    Files.writeString(file, text, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
  }

  private suspend fun until(what: String, check: () -> Boolean) = withTimeout(10_000) {
    while (!check()) delay(10)
  }.let { assertTrue(check(), what) }

  private class Seen {
    val ends = CopyOnWriteArrayList<TaskEnd>()
    val threads = CopyOnWriteArrayList<String>()
    val exits = java.util.concurrent.atomic.AtomicInteger()
  }

  private fun follower(
    scope: CoroutineScope, seen: Seen, file: () -> Path?, sizeAtStart: Long = 0, running: () -> Set<String> = { setOf(task) },
    exited: CompletableDeferred<Int>? = null,
  ) = BackgroundFollower(
    scope, pollMs = 20, file = { seen.threads += Thread.currentThread().name; file() }, sizeAtStart = sizeAtStart, running = running, exited = exited,
    onEnd = { seen.threads += Thread.currentThread().name; seen.ends += it }, onExit = { seen.exits.incrementAndGet() },
  )

  @Test
  fun `a line for a running task that is added after the start reaches the caller once`() = agentTest { background ->
    val file = recordPath()
    add(file, RECORDED_END.replace("completed", "failed") + "\n")
    val seen = Seen()
    val follower = follower(background, seen, { file }, sizeAtStart = Files.size(file))
    delay(100)
    // The line from before the start is of an earlier task with the same id: it is in the look back, and is told.
    assertEquals(listOf(BackgroundState.FAILED), seen.ends.map { it.state })
    add(file, "{\"type\":\"user\"}\n$RECORDED_END\n")
    until("the end is told") { seen.ends.size == 2 }
    delay(100)
    assertEquals(listOf(TaskEnd(task, BackgroundState.FAILED, 0), TaskEnd(task, BackgroundState.FINISHED, 0)), seen.ends.toList())
    assertTrue(follower.job.isActive)
  }

  @Test
  fun `a line of a task that does not run is not told`() = agentTest { background ->
    val file = recordPath()
    add(file, "")
    val seen = Seen()
    follower(background, seen, { file }, running = { setOf("other") })
    add(file, "$RECORDED_END\n")
    delay(150)
    assertEquals(emptyList<TaskEnd>(), seen.ends.toList())
  }

  @Test
  fun `with no file at first, the end is still found when the file comes`() = agentTest { background ->
    val file = recordPath()
    val seen = Seen()
    val follower = follower(background, seen, { file.takeIf { Files.exists(it) } })
    delay(100)
    assertTrue(follower.job.isActive)
    add(file, "$RECORDED_END\n")
    until("the end is told") { seen.ends.size == 1 }
  }

  @Test
  fun `a read that fails changes nothing, and the next read gives the line`() = agentTest { background ->
    val file = recordPath()
    val seen = Seen()
    // The file is named before it is there: the open fails.
    val follower = follower(background, seen, { file })
    delay(100)
    assertTrue(follower.job.isActive)
    assertEquals(emptyList<TaskEnd>(), seen.ends.toList())
    add(file, "$RECORDED_END\n")
    until("the end is told") { seen.ends.size == 1 }
  }

  @Test
  fun `the job ends when no task runs`() = agentTest { background ->
    val file = recordPath()
    add(file, "")
    val running = java.util.concurrent.atomic.AtomicReference(setOf(task))
    val seen = Seen()
    val follower = follower(background, seen, { file }, running = { running.get() })
    delay(100)
    assertTrue(follower.job.isActive)
    running.set(emptySet())
    withTimeout(5_000) { follower.job.join() }
    assertFalse(follower.job.isCancelled)
    val asked = seen.threads.size
    delay(100)
    assertEquals(asked, seen.threads.size)
  }

  @Test
  fun `the job ends when its scope is cancelled`() = agentTest { background ->
    val file = recordPath()
    add(file, "")
    val scope = CoroutineScope(background.coroutineContext + Job())
    val follower = follower(scope, Seen(), { file })
    delay(60)
    scope.cancel()
    withTimeout(5_000) { follower.job.join() }
    assertTrue(follower.job.isCancelled)
  }

  @Test
  fun `the exit of the agent is told once, and the job ends`() = agentTest { background ->
    val file = recordPath()
    add(file, "")
    val exited = CompletableDeferred<Int>()
    val seen = Seen()
    val follower = follower(background, seen, { file }, exited = exited)
    delay(100)
    assertEquals(0, seen.exits.get())
    exited.complete(1)
    withTimeout(5_000) { follower.job.join() }
    assertEquals(1, seen.exits.get())
  }

  @Test
  fun `the reads and the ends run on a thread that is not the caller's`() = agentTest { background ->
    val file = recordPath()
    add(file, "")
    val seen = Seen()
    follower(background, seen, { file })
    add(file, "$RECORDED_END\n")
    until("the end is told") { seen.ends.size == 1 }
    val caller = Thread.currentThread().name
    assertTrue(seen.threads.isNotEmpty())
    for (name in seen.threads) {
      assertTrue("DefaultDispatcher" in name, name)
      assertTrue(name != caller, name)
    }
  }

  @Test
  fun `an end that the caller cannot take does not stop the follower`() = agentTest { background ->
    val file = recordPath()
    add(file, "")
    val ends = CopyOnWriteArrayList<TaskEnd>()
    val follower = BackgroundFollower(
      background, pollMs = 20, file = { file }, sizeAtStart = 0, running = { setOf(task, "second") }, exited = null,
      onEnd = { if (it.taskId == task) throw IllegalStateException("Thread x does not exist.") else ends += it }, onExit = {},
    )
    add(file, "$RECORDED_END\n")
    delay(100)
    assertTrue(follower.job.isActive)
    add(file, RECORDED_END.replace(task, "second") + "\n")
    until("the second end is told") { ends.size == 1 }
    assertEquals("second", ends.single().taskId)
    assertTrue(follower.job.isActive)
  }

  @Test
  fun `the follower ends at once when no task runs after a line, and asks no more`() = agentTest { background ->
    val file = recordPath()
    add(file, "")
    val ends = CopyOnWriteArrayList<TaskEnd>()
    val emptyAnswers = java.util.concurrent.atomic.AtomicInteger()
    val follower = BackgroundFollower(
      background, pollMs = 20, file = { file }, sizeAtStart = 0, exited = null,
      // The one task is over after its end was told.
      running = { if (ends.isEmpty()) setOf(task) else emptySet<String>().also { emptyAnswers.incrementAndGet() } },
      onEnd = { ends += it }, onExit = {},
    )
    // Two lines in one read.
    add(file, "$RECORDED_END\n$RECORDED_END\n")
    withTimeout(5_000) { follower.job.join() }
    delay(100)
    assertEquals(1, ends.size)
    assertEquals(1, emptyAnswers.get())
  }
  /** The line of Claude's record that tells the end of a turn at the time [at]. Only the fields that j3 reads. */
  private fun summary(at: Long) = """{"type":"system","subtype":"stop_hook_summary","timestamp":"${java.time.Instant.ofEpochMilli(at)}"}"""

  /** An own turn that started at [startedAt]. It has no events. */
  private class Own(override val startedAt: Long, override val endedBy: String? = null) : j3.agents.OwnTurn {
    override val events = kotlinx.coroutines.flow.emptyFlow<j3.agents.AgentEvent>()
    override fun end(reason: String) {}
  }

  @Test
  fun `with no task and an own turn open, a summary line that is not before its start reaches the caller once`() = agentTest { background ->
    val file = recordPath()
    val start = 1_765_000_000_000
    // The summary of the turn of the prompt is in the look back. It is before the start of the own turn.
    add(file, summary(start - 1) + "\n")
    val ends = CopyOnWriteArrayList<Long>()
    val own = Own(start)
    val follower = BackgroundFollower(
      background, pollMs = 20, file = { file }, sizeAtStart = Files.size(file), running = { emptySet() }, exited = null, onEnd = {}, onExit = {},
      ownTurn = { own }, onTurnEnd = { ends += it.startedAt },
    )
    delay(150)
    assertEquals(emptyList<Long>(), ends.toList())
    assertTrue(follower.job.isActive)
    add(file, "{\"type\":\"user\"}\n" + summary(start) + "\n" + summary(start + 5) + "\n")
    until("the end of the turn is told") { ends.isNotEmpty() }
    delay(100)
    assertEquals(listOf(start), ends.toList())
  }

  @Test
  fun `the job ends when the own turn is closed and no task runs`() = agentTest { background ->
    val file = recordPath()
    add(file, "")
    val open = java.util.concurrent.atomic.AtomicReference<j3.agents.OwnTurn?>(Own(5L))
    val asked = java.util.concurrent.atomic.AtomicInteger()
    val follower = BackgroundFollower(
      background, pollMs = 20, file = { file }, sizeAtStart = 0, running = { emptySet() }, exited = null, onEnd = {}, onExit = {},
      ownTurn = { open.get() }, onTurnEnd = {}, over = { asked.incrementAndGet(); true },
    )
    delay(100)
    assertTrue(follower.job.isActive)
    assertEquals(0, asked.get())
    open.set(null)
    withTimeout(5_000) { follower.job.join() }
    assertFalse(follower.job.isCancelled)
    assertEquals(1, asked.get())
  }

  @Test
  fun `a follower that its owner does not let go reads on`() = agentTest { background ->
    val file = recordPath()
    add(file, "")
    val seen = Seen()
    val let = java.util.concurrent.atomic.AtomicBoolean(false)
    val running = java.util.concurrent.atomic.AtomicReference(emptySet<String>())
    val follower = BackgroundFollower(
      background, pollMs = 20, file = { file }, sizeAtStart = 0, running = { running.get() }, exited = null, onEnd = { seen.ends += it }, onExit = {},
      over = { let.get() },
    )
    delay(100)
    assertTrue(follower.job.isActive)
    // A task that starts in that time is followed by the same follower.
    running.set(setOf(task))
    add(file, "$RECORDED_END\n")
    until("the end is told") { seen.ends.size == 1 }
    running.set(emptySet())
    let.set(true)
    withTimeout(5_000) { follower.job.join() }
  }

  @Test
  fun `with a task and an own turn, one read finds the end of both, and the follower stays for the own turn`() = agentTest { background ->
    val file = recordPath()
    // Both lines are there before the first read. The next read is a minute away.
    add(file, "$RECORDED_END\n" + summary(1_765_000_000_000) + "\n")
    val seen = Seen()
    val ends = CopyOnWriteArrayList<Long>()
    val running = java.util.concurrent.atomic.AtomicReference(setOf(task))
    val own = Own(7L)
    val follower = BackgroundFollower(
      background, pollMs = 60_000, file = { file }, sizeAtStart = 0, running = { running.get() }, exited = null,
      onEnd = { seen.ends += it; running.set(emptySet()) }, onExit = {},
      ownTurn = { own }, onTurnEnd = { ends += it.startedAt },
    )
    until("both ends are told") { seen.ends.size == 1 && ends.size == 1 }
    assertEquals(listOf(7L), ends.toList())
    // The task ended, and the own turn is open: the follower reads on.
    delay(100)
    assertTrue(follower.job.isActive)
  }

  @Test
  fun `Codex on 8c046a64e155 - a summary that was read before the own turn was open ends that turn`() = agentTest { background ->
    val file = recordPath()
    add(file, "")
    val ends = CopyOnWriteArrayList<Long>()
    val open = java.util.concurrent.atomic.AtomicReference<j3.agents.OwnTurn?>(null)
    val reads = java.util.concurrent.atomic.AtomicInteger()
    // A task runs, so the follower reads while the session has no own turn yet.
    BackgroundFollower(
      background, pollMs = 20, file = { reads.incrementAndGet(); file }, sizeAtStart = 0, running = { setOf(task) }, exited = null, onEnd = {}, onExit = {},
      ownTurn = { open.get() }, onTurnEnd = { ends += it.startedAt },
    )
    val time = 1_765_000_000_000
    add(file, summary(time) + "\n")
    // Two more reads started after the line was added: the first of them read the line, with no own turn open.
    val before = reads.get()
    until("the summary is read") { reads.get() >= before + 2 }
    // The session takes the own turn late. The turn started before the summary.
    open.set(Own(time - 10))
    until("the end of the turn is told") { ends.isNotEmpty() }
    assertEquals(listOf(time - 10), ends.toList())
    // One summary ends one turn. A turn that started after the summary is not ended by it.
    open.set(Own(time - 5))
    delay(150)
    open.set(Own(time + 10))
    delay(150)
    assertEquals(listOf(time - 10), ends.toList())
  }

  @Test
  fun `Codex on 8c046a64e155 - two own turns that started at the same time each get their own end`() = agentTest { background ->
    val file = recordPath()
    add(file, "")
    val ends = CopyOnWriteArrayList<j3.agents.OwnTurn>()
    val start = 1_765_000_000_000
    val first = Own(start)
    val second = Own(start)
    val open = java.util.concurrent.atomic.AtomicReference<j3.agents.OwnTurn?>(first)
    // A task runs, so one follower sees both turns.
    BackgroundFollower(
      background, pollMs = 20, file = { file }, sizeAtStart = 0, running = { setOf(task) }, exited = null, onEnd = {}, onExit = {},
      ownTurn = { open.get() }, onTurnEnd = { ends += it },
    )
    add(file, summary(start + 1) + "\n")
    until("the end of the first turn is told") { ends.size == 1 }
    open.set(second)
    delay(150)
    assertEquals(1, ends.size)
    add(file, summary(start + 2) + "\n")
    until("the end of the second turn is told") { ends.size == 2 }
    assertTrue(ends[0] === first && ends[1] === second)
  }

  @Test
  fun `with no own turn a summary line tells nothing`() = agentTest { background ->
    val file = recordPath()
    add(file, "")
    val ends = CopyOnWriteArrayList<Long>()
    BackgroundFollower(
      background, pollMs = 20, file = { file }, sizeAtStart = 0, running = { setOf(task) }, exited = null, onEnd = {}, onExit = {},
      onTurnEnd = { ends += it.startedAt },
    )
    add(file, summary(1_765_000_000_000) + "\n")
    delay(150)
    assertEquals(emptyList<Long>(), ends.toList())
  }

  @Test
  fun `a round reads now, and returns when the read is done`() = agentTest { background ->
    val file = recordPath()
    add(file, "")
    val seen = Seen()
    val follower = BackgroundFollower(
      background, pollMs = 60_000, file = { file }, sizeAtStart = 0, running = { setOf(task) }, exited = null, onEnd = { seen.ends += it }, onExit = {},
    )
    // The first read is over, and the next one is a minute away.
    delay(150)
    add(file, "$RECORDED_END\n")
    withTimeout(5_000) { follower.round() }
    assertEquals(1, seen.ends.size)
    // A second round reads again.
    add(file, RECORDED_END.replace("completed", "failed") + "\n")
    withTimeout(5_000) { follower.round() }
    assertEquals(2, seen.ends.size)
    assertTrue(follower.job.isActive)
  }

  @Test
  fun `a round of a follower that ended returns at once`() = agentTest { background ->
    val file = recordPath()
    add(file, "")
    val follower = BackgroundFollower(background, pollMs = 60_000, file = { file }, sizeAtStart = 0, running = { emptySet() }, exited = null, onEnd = {}, onExit = {})
    withTimeout(5_000) { follower.job.join() }
    withTimeout(1_000) { follower.round() }
    // A follower that ends while a round waits lets the round go.
    val running = java.util.concurrent.atomic.AtomicReference(setOf(task))
    val slow = BackgroundFollower(
      background, pollMs = 20, file = { Thread.sleep(150); running.set(emptySet()); file }, sizeAtStart = 0, running = { running.get() }, exited = null, onEnd = {}, onExit = {},
    )
    withTimeout(5_000) { slow.round() }
  }

  @Test
  fun `Codex on 5d628263e819 - an own turn that ended already does not take the end of the next own turn`() = agentTest { background ->
    val file = recordPath()
    add(file, "")
    val ends = CopyOnWriteArrayList<Long>()
    val open = java.util.concurrent.atomic.AtomicReference<j3.agents.OwnTurn?>(null)
    val reads = java.util.concurrent.atomic.AtomicInteger()
    BackgroundFollower(
      background, pollMs = 20, file = { reads.incrementAndGet(); file }, sizeAtStart = 0, running = { setOf(task) }, exited = null, onEnd = {}, onExit = {},
      ownTurn = { open.get() }, onTurnEnd = { ends += it.startedAt },
    )
    suspend fun twoReads() {
      val before = reads.get()
      until("two more reads") { reads.get() >= before + 2 }
    }
    val time = 1_765_000_000_000
    // The record tells an end while the session reads no own turn.
    add(file, summary(time) + "\n")
    twoReads()
    // The session still reads a turn that the mark on the wire ended. The end of the record is not for it.
    open.set(Own(time - 10, endedBy = "mark"))
    twoReads()
    assertEquals(emptyList<Long>(), ends.toList())
    // The next own turn is open at the connection. It gets the end.
    open.set(Own(time - 5))
    until("the end of the open turn is told") { ends.isNotEmpty() }
    assertEquals(listOf(time - 5), ends.toList())
  }

  @Test
  fun `an end that the follower has read and not told yet is told by the last read`() = agentTest { background ->
    // The session lets the agent go right between the read of the record and the look at its lines.
    val file = recordPath()
    add(file, "$RECORDED_END\n")
    val seen = Seen()
    val here = java.util.concurrent.CountDownLatch(1)
    val goOn = java.util.concurrent.CountDownLatch(1)
    lateinit var follower: BackgroundFollower
    follower = BackgroundFollower(
      background, pollMs = 20, file = { file }, sizeAtStart = 0, running = { setOf(task) }, exited = null, onEnd = { seen.ends += it }, onExit = {},
      // The follower asks for the own turn before it takes each line.
      ownTurn = {
        if (follower.reads > 0 && here.count > 0) {
          here.countDown()
          goOn.await(10, java.util.concurrent.TimeUnit.SECONDS)
        }
        null
      },
    )
    try {
      kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        assertTrue(here.await(10, java.util.concurrent.TimeUnit.SECONDS))
        val last = Thread { follower.drainNow() }
        last.start()
        last.join(10_000)
        assertEquals(listOf(BackgroundState.FINISHED), seen.ends.map { it.state })
      }
    }
    finally {
      goOn.countDown()
    }
    delay(100)
    assertEquals(1, seen.ends.size)
  }
}
