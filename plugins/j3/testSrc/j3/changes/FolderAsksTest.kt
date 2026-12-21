package j3.changes

import j3.agents.ToolStatus
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class FolderAsksTest {
  private fun call(kind: String, status: ToolStatus = ToolStatus.RUNNING, endedAt: Long? = null, output: String? = null, parent: String? = null) =
    TranscriptItem.ToolCall("c", "Run", kind, status, output = output, startedAt = 1, endedAt = endedAt, parent = parent)

  private fun thread(state: ThreadState) = J3Thread("t", "Title", "/w/shop", "replay", null, state, null, 1, 1)

  @Test
  fun `each kind of call can write but read, search, fetch and think`() {
    for (kind in listOf("read", "search", "fetch", "think", "Read")) assertFalse(canWrite(kind), kind)
    for (kind in listOf("edit", "delete", "move", "execute", "other", "switch_mode", "something new", "")) assertTrue(canWrite(kind), kind)
  }

  @Test
  fun `words, thoughts, plans and calls that still run ask for nothing`() {
    assertNull(askOf(null, TranscriptItem.AgentMessage("m", "a")))
    assertNull(askOf(TranscriptItem.AgentMessage("m", "a"), TranscriptItem.AgentMessage("m", "a word")))
    assertNull(askOf(null, TranscriptItem.Thought("th", "hm")))
    assertNull(askOf(null, TranscriptItem.Plan("p", emptyList())))
    assertNull(askOf(null, call("execute")))
    assertNull(askOf(call("execute"), call("execute", output = "more")))
  }

  @Test
  fun `a call that can write asks once, when it ends`() {
    assertEquals(AskWhy.CALL_ENDED, askOf(call("edit"), call("edit", ToolStatus.DONE, endedAt = 9)))
    assertEquals(AskWhy.CALL_ENDED, askOf(call("execute"), call("execute", ToolStatus.FAILED, endedAt = 9)))
    // First seen at its end.
    assertEquals(AskWhy.CALL_ENDED, askOf(null, call("edit", ToolStatus.DONE, endedAt = 9)))
    assertEquals(AskWhy.CALL_ENDED, askOf(call("edit", parent = "agent"), call("edit", ToolStatus.DONE, endedAt = 9, parent = "agent")))
    assertNull(askOf(call("execute", ToolStatus.DONE, endedAt = 9), call("execute", ToolStatus.DONE, endedAt = 9, output = "more")))
    for (kind in listOf("read", "search", "fetch", "think")) assertNull(askOf(call(kind), call(kind, ToolStatus.DONE, endedAt = 9)), kind)
  }

  @Test
  fun `a background command asks when it ends, and not when it starts`() {
    fun task(state: String) = TranscriptItem.Background("b", "1", "c", "make", "/tmp/out", 1, state = state)
    assertNull(askOf(null, task("running")))
    assertNull(askOf(task("running"), task("running").copy(exit = null, sessionId = "s")))
    assertEquals(AskWhy.COMMAND_ENDED, askOf(task("running"), task("done")))
    assertNull(askOf(task("done"), task("done").copy(exit = 0)))
  }

  @Test
  fun `the end of a turn asks, and no other change of a thread`() {
    assertEquals(AskWhy.TURN_ENDED, askOf(thread(ThreadState.WORKING), thread(ThreadState.IDLE)))
    assertEquals(AskWhy.TURN_ENDED, askOf(thread(ThreadState.WAITING), thread(ThreadState.IDLE)))
    assertEquals(AskWhy.TURN_ENDED, askOf(thread(ThreadState.WORKING), thread(ThreadState.SETTLED)))
    assertNull(askOf(thread(ThreadState.IDLE), thread(ThreadState.WORKING)))
    assertNull(askOf(thread(ThreadState.WORKING), thread(ThreadState.WAITING)))
    assertNull(askOf(thread(ThreadState.IDLE), thread(ThreadState.SETTLED)))
    assertNull(askOf(thread(ThreadState.WORKING), thread(ThreadState.WORKING).copy(title = "New", usage = null, pinned = true)))
  }

  @Test
  fun `a change concerns the folder itself, a folder in it and a folder that it is in`() {
    assertTrue(concerns("/w/shop", "/w/shop"))
    assertTrue(concerns("/w/shop/", "/w/shop"))
    assertTrue(concerns("/w/shop/backend", "/w/shop"))
    assertTrue(concerns("/w/shop", "/w/shop/backend/"))
    assertTrue(concerns("/w", "/"))
    assertFalse(concerns("/a/b", "/a/bc"))
    assertFalse(concerns("/a/bc", "/a/b"))
    assertFalse(concerns("", "/a"))
  }

  @Test
  fun `each ask counts, also two at the same moment`() {
    val asks = FolderAsks()
    assertEquals(0, asks.of("/w/shop"))
    val go = CountDownLatch(1)
    val askers = List(8) { thread { go.await(); repeat(250) { asks.ask("/w/shop", AskWhy.CALL_ENDED) } } }
    go.countDown()
    askers.forEach { it.join() }
    assertEquals(2000, asks.of("/w/shop/"))
    asks.ask("/w/shop/backend/", AskWhy.J3_WROTE)
    assertEquals(2001, asks.of("/w/shop"))
    assertEquals(2001, asks.of("/w/shop/backend"))
    assertEquals(0, asks.of("/w/other"))
  }

  @Test
  fun `an agent or a command of j3 works in a folder`() {
    fun at(state: ThreadState, folder: String = "/w/shop", agents: Int = 0) = thread(state).copy(projectPath = folder, live = j3.threads.LiveCounts(subagents = agents))
    fun works(vararg threads: J3Thread, commands: Set<String> = emptySet(), terminals: Set<String> = emptySet()) = worksIn("/w/shop", threads.toList(), commands, terminals)
    assertTrue(works(at(ThreadState.IDLE), at(ThreadState.WORKING)))
    assertTrue(works(at(ThreadState.WAITING)))
    assertTrue(works(at(ThreadState.IDLE, agents = 1)))
    // A live background command counts too (#79).
    assertTrue(works(at(ThreadState.IDLE).copy(live = j3.threads.LiveCounts(commands = 1))))
    assertTrue(works(at(ThreadState.IDLE), commands = setOf("/w/shop")))
    assertTrue(works(terminals = setOf("/w/shop/backend")))
    assertFalse(works())
    assertFalse(works(at(ThreadState.IDLE), at(ThreadState.SETTLED)))
    assertFalse(works(at(ThreadState.WORKING, "/w/shop-2"), commands = setOf("/w/x"), terminals = setOf("/w/y")))
    // A thread with a worktree works there, and not in the folder of the project.
    assertFalse(works(at(ThreadState.WORKING).copy(worktreePath = "/trees/shop/fix")))
  }
}
