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
}
