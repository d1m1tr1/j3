package j3.ui.chat

import j3.sessions.TailRead
import j3.threads.BackgroundState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class BackgroundDetailsTest {
  private fun row(id: String, command: String, startedAt: Long = 0, state: BackgroundState = BackgroundState.RUNNING, exit: Int? = null, endedAt: Long? = null) =
    BackgroundRow(id, command, startedAt, state, exit, endedAt, "/tmp/p/s/tasks/$id.output", "s")

  private val suite = row("a", "./gradlew test --tests 'app.*'")
  private val server = row("b", "npm run dev", startedAt = 60_000)
  private val now = 724_000L

  @Test
  fun `two running tasks give two blocks, in the order they started`() {
    val (shown, blocks) = detailsBlocks(emptyList(), listOf(suite, server), setOf("a", "b"), now)
    assertEquals(listOf("a", "b"), shown)
    assertEquals(
      listOf(BackgroundBlock("a", "./gradlew test --tests 'app.*'", "Running · 12m 04s", running = true), BackgroundBlock("b", "npm run dev", "Running · 11m 04s", running = true)),
      blocks,
    )
  }

  private val waiter = row("w", "Wait and say ok", startedAt = 30_000).copy(kind = j3.threads.BackgroundKind.SUBAGENT, toolKey = "t1-tool-w")

  @Test
  fun `a command and a subagent that run give two blocks in the order they started, each with its kind`() {
    val (shown, blocks) = detailsBlocks(emptyList(), listOf(suite, waiter), setOf("a", "w"), now)
    assertEquals(listOf("a", "w"), shown)
    assertEquals(
      listOf(
        BackgroundBlock("a", "./gradlew test --tests 'app.*'", "Running · 12m 04s", running = true, kind = j3.threads.BackgroundKind.COMMAND),
        BackgroundBlock("w", "Wait and say ok", "Running · 11m 34s", running = true, kind = j3.threads.BackgroundKind.SUBAGENT),
      ),
      blocks,
    )
  }

  @Test
  fun `a subagent that ends keeps its block, with its end words and no exit code`() {
    val shown = listOf("w")
    fun ended(state: BackgroundState, seconds: Long?) = waiter.copy(state = state, endedAt = seconds?.let { 30_000 + it * 1000 })
    fun block(row: BackgroundRow) = detailsBlocks(shown, listOf(row), emptySet(), now).second.single()
    assertEquals(BackgroundBlock("w", "Wait and say ok", "Finished · 35m 00s", running = false, kind = j3.threads.BackgroundKind.SUBAGENT), block(ended(BackgroundState.FINISHED, 2_100)))
    assertEquals("Failed · 2m 00s", block(ended(BackgroundState.FAILED, 120)).state)
    assertEquals("Stopped · 1h 05m", block(ended(BackgroundState.STOPPED, 3_900)).state)
    assertEquals("Ended with its session", block(ended(BackgroundState.GONE, null)).state)
    // A running subagent that no live session follows reads as ended.
    assertEquals("Ended with its session", block(waiter).state)
    // An exit code that an item of another build has is not said for a subagent.
    assertEquals("Finished · 35m 00s", block(ended(BackgroundState.FINISHED, 2_100).copy(exit = 0)).state)
  }

  @Test
  fun `the head of a block names its kind, and a subagent has words in the place of an output`() {
    assertEquals("Command", blockHead(j3.threads.BackgroundKind.COMMAND))
    assertEquals("Subagent", blockHead(j3.threads.BackgroundKind.SUBAGENT))
    assertEquals("Its steps are in the conversation, under its row.", SUBAGENT_STEPS)
  }

  @Test
  fun `a task that ends while the dialog is open keeps its block, with its end words`() {
    val (shown, _) = detailsBlocks(emptyList(), listOf(suite, server), setOf("a", "b"), now)
    val ended = suite.copy(state = BackgroundState.FINISHED, exit = 0, endedAt = 1_000_000)
    val (after, blocks) = detailsBlocks(shown, listOf(ended, server), setOf("b"), now + 300_000)
    assertEquals(listOf("a", "b"), after)
    assertEquals(BackgroundBlock("a", suite.command, "Finished (exit 0) · 16m 40s", running = false), blocks[0])
    assertEquals(BackgroundBlock("b", "npm run dev", "Running · 16m 04s", running = true), blocks[1])
  }

  @Test
  fun `a task that starts while the dialog is open is added at the end`() {
    val (shown, first) = detailsBlocks(emptyList(), listOf(server), setOf("b"), now)
    assertEquals(listOf("b"), first.map { it.taskId })
    val late = row("c", "sleep 9", startedAt = 700_000)
    // An older command that is listed before it in the thread, and that the dialog did not show, is not added.
    val old = row("z", "old", state = BackgroundState.STOPPED, endedAt = 5_000)
    val (after, blocks) = detailsBlocks(shown, listOf(old, server, late), setOf("b", "c"), now)
    assertEquals(listOf("b", "c"), after)
    assertEquals(listOf("b", "c"), blocks.map { it.taskId })
  }

  @Test
  fun `an ended task that was never shown gets no block, and a shown task that the thread lost gets none`() {
    val ended = suite.copy(state = BackgroundState.FAILED, exit = 1, endedAt = 41_000)
    assertEquals(emptyList<String>() to emptyList<BackgroundBlock>(), detailsBlocks(emptyList(), listOf(ended), emptySet(), now))
    val (shown, blocks) = detailsBlocks(listOf("a", "b"), listOf(server), setOf("b"), now)
    assertEquals(listOf("a", "b"), shown)
    assertEquals(listOf("b"), blocks.map { it.taskId })
  }

  @Test
  fun `a running task that no live session follows is not added, and reads as ended when it was shown`() {
    assertEquals(emptyList<BackgroundBlock>(), detailsBlocks(emptyList(), listOf(suite), emptySet(), now).second)
    assertEquals(listOf(BackgroundBlock("a", suite.command, "Ended with its session", running = false)), detailsBlocks(listOf("a"), listOf(suite), emptySet(), now).second)
  }

  @Test
  fun `the state of a task says how it ended and how long it ran`() {
    assertEquals("Running · 12m 04s", detailsState(suite, now))
    assertEquals("Running · 0s", detailsState(suite.copy(startedAt = now + 5_000), now))
    assertEquals("Finished (exit 0) · 16m 40s", detailsState(suite.copy(state = BackgroundState.FINISHED, exit = 0, endedAt = 1_000_000), now))
    assertEquals("Finished · 5s", detailsState(suite.copy(state = BackgroundState.FINISHED, endedAt = 5_000), now))
    assertEquals("Failed (exit 1) · 41s", detailsState(suite.copy(state = BackgroundState.FAILED, exit = 1, endedAt = 41_000), now))
    assertEquals("Failed · 41s", detailsState(suite.copy(state = BackgroundState.FAILED, endedAt = 41_000), now))
    assertEquals("Stopped · 2h 05m", detailsState(suite.copy(state = BackgroundState.STOPPED, endedAt = 7_500_000), now))
    assertEquals("Ended with its session", detailsState(suite.copy(state = BackgroundState.GONE), now))
    assertEquals("Ended with its session · 3m 00s", detailsState(suite.copy(state = BackgroundState.GONE, endedAt = 180_000), now))
    // An end with no time has no time.
    assertEquals("Finished (exit 0)", detailsState(suite.copy(state = BackgroundState.FINISHED, exit = 0), now))
  }

  @Test
  fun `the words in the place of the output`() {
    assertEquals("No output yet.", tailWords(TailRead.Empty))
    assertEquals("The output cannot be read.", tailWords(TailRead.Unreadable))
    assertNull(tailWords(TailRead.Text("done")))
    assertEquals("Background work", DETAILS_TITLE)
  }
}
