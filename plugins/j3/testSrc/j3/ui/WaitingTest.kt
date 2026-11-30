package j3.ui

import j3.agents.PermissionChoice
import j3.agents.ToolStatus
import j3.threads.J3Thread
import j3.threads.SubagentInfo
import j3.threads.SubagentState
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class WaitingTest {
  private val minute = 60_000L
  private val now = 1_000_000_000L
  private val choices = listOf(PermissionChoice("allow", "Allow", true), PermissionChoice("reject", "Reject", false))

  private fun thread(state: ThreadState, question: Boolean = false, subagents: List<SubagentInfo> = emptyList()) =
    J3Thread("t", "Tidy routes", "/p", "claude", null, state, null, 0, now - 2 * minute, question = question, subagents = subagents)

  private fun call(key: String, title: String, status: ToolStatus = ToolStatus.RUNNING, kind: String = "execute", started: Long? = now - 7 * minute) =
    TranscriptItem.ToolCall(key, title, kind, status, startedAt = started, endedAt = if (status == ToolStatus.DONE) now else null)

  private val user = TranscriptItem.UserMessage("t1-u", "go")

  @Test
  fun `the words for what a thread does or waits for, as the board writes them`() {
    val running = waitingLine(ThreadNow.Running("./bazel.cmd test //plugins/j3:j3-tests_test --cache_test_results=no", now - 7 * minute), now)!!
    assertEquals(WaitingLine("Running ", "./bazel.cmd test //plugins/j3:j3-tests_…", " · 7m"), running)
    assertEquals(40, running.code.length)
    assertEquals("Running ./bazel.cmd test //plugins/j3:j3-tests_… · 7m", running.text)
    // A row of the list and the bottom bar say the program and its first word.
    assertEquals("Running bazel.cmd test · 7m", waitingLine(ThreadNow.Running("./bazel.cmd test //plugins/j3:j3-tests_test", now - 7 * minute), now, short = true)!!.text)
    assertEquals("Running tools/lint.sh", waitingLine(ThreadNow.Running("tools/lint.sh\nsecond line", null), now)!!.text)
    assertEquals("Running a command · 0s", waitingLine(ThreadNow.Running("  ", now + 5_000), now)!!.text)
    val you = waitingLine(ThreadNow.ForUser(ThreadNow.Ask.APPROVAL, now - 2 * minute), now)!!
    assertEquals(WaitingLine("Waiting for you", "", " · 2m · an approval", forUser = true), you)
    assertEquals("Waiting for you · 45s · a question", waitingLine(ThreadNow.ForUser(ThreadNow.Ask.QUESTION, now - 45_000), now)!!.text)
    assertEquals("Waiting for you · a plan", waitingLine(ThreadNow.ForUser(ThreadNow.Ask.PLAN, null), now)!!.text)
    assertEquals(WaitingLine("Waiting for Codex check", "", " · 3m"), waitingLine(ThreadNow.ForCheck("Codex", now - 3 * minute), now))
    assertEquals(WaitingLine("Waiting for ", "dev-app", " · held by “Fix paste” · 3m"), waitingLine(ThreadNow.ForResource("dev-app", "Fix paste", 3 * minute), now))
    assertEquals("Waiting for dev-app · held by “Fix paste”", waitingLine(ThreadNow.ForResource("dev-app", "Fix paste", null), now)!!.text)
    assertNull(waitingLine(null, now))
  }

  @Test
  fun `what a thread does is read from its state and its transcript`() {
    // The newest command of the turn that still runs, by the time of the call itself.
    val items = listOf(user, call("a", "ls", ToolStatus.DONE), call("b", "`./bazel.cmd test //x`"), call("c", "Read a.kt", kind = "read"))
    assertEquals(ThreadNow.Running("./bazel.cmd test //x", now - 7 * minute), threadNow(thread(ThreadState.WORKING), items))
    // No turn runs: a call that was left open runs nothing.
    assertNull(threadNow(thread(ThreadState.IDLE), items))
    // A thread that only thinks, or whose commands have ended, says nothing.
    assertNull(threadNow(thread(ThreadState.WORKING), listOf(user, call("a", "ls", ToolStatus.DONE))))
    // A command of an earlier turn that was left open is not of this one.
    assertNull(threadNow(thread(ThreadState.WORKING), listOf(user, call("a", "sleep 100"), TranscriptItem.UserMessage("t2-u", "again"))))
    // The check of another agent that runs is said before the command.
    val checking = thread(ThreadState.WORKING, subagents = listOf(SubagentInfo("k", "review", "codex:codex-rescue", SubagentState.RUNNING, startedAt = now - 3 * minute)))
    assertEquals(ThreadNow.ForCheck("Codex", now - 3 * minute), threadNow(checking, items))
    // Waiting for the user: an approval since its call began, a plan, a question.
    val asked = items + TranscriptItem.Permission("p", "b", "Run?", choices)
    assertEquals(ThreadNow.ForUser(ThreadNow.Ask.APPROVAL, now - 7 * minute), threadNow(thread(ThreadState.WAITING), asked))
    val plan = listOf(user, call("r", "Plan", kind = "switch_mode", started = now - minute), TranscriptItem.Permission("p", "r", "Plan", choices))
    assertEquals(ThreadNow.ForUser(ThreadNow.Ask.PLAN, now - minute), threadNow(thread(ThreadState.WAITING), plan))
    val question = listOf(user, TranscriptItem.Question("q", "Which one?", emptyList()))
    assertEquals(ThreadNow.ForUser(ThreadNow.Ask.QUESTION, now - 2 * minute), threadNow(thread(ThreadState.WAITING, question = true), question))
  }

  @Test
  fun `a command that waits for a resource says so, after the user's answer and before a command that runs`() {
    val waits = j3.actions.ThreadResources(waits = listOf(j3.actions.WaitRow("dev-app", "other", "npm run dev", 3 * minute, "Test", holderTitle = "Fix paste")))
    val running = ThreadNow.Running("ls", now)
    assertEquals(ThreadNow.ForResource("dev-app", "Fix paste now", 3 * minute), withResource(running, waits) { "Fix paste now" })
    // A thread that is gone is named as it was called when it took the name.
    assertEquals(ThreadNow.ForResource("dev-app", "Fix paste", 3 * minute), withResource(null, waits) { it })
    val you = ThreadNow.ForUser(ThreadNow.Ask.APPROVAL, now)
    assertEquals(you, withResource(you, waits) { it })
    assertEquals(running, withResource(running, j3.actions.ThreadResources()) { it })
    assertEquals(running, withResource(running, null) { it })
  }

  @Test
  fun `a command with no output for five minutes says so, and no longer after its next line`() {
    val started = now - 12 * minute
    assertEquals("no output for 12m", quietNote(started, null, now))
    assertEquals("no output for 5m", quietNote(started, now - 5 * minute, now))
    assertNull(quietNote(started, now - 5 * minute + 1, now))
    assertNull(quietNote(started, now - 1_000, now))
    assertNull(quietNote(now - 4 * minute, null, now))
    assertNull(quietNote(null, null, now))
    assertEquals("no output for 6m", quietNote(null, now - 6 * minute, now))
  }

  // --- Codex on waiting that shows ---------------------------------------------------------------------------------

  @Test
  fun `a command the user refused, or whose request ended with no answer, does not run`() {
    val refused = listOf(user, call("a", "rm -rf build", ToolStatus.PENDING), TranscriptItem.Permission("p", "a", "Run?", choices, "reject", resolved = true))
    assertNull(threadNow(thread(ThreadState.WORKING), refused))
    val dismissed = listOf(user, call("a", "rm -rf build", ToolStatus.PENDING), TranscriptItem.Permission("p", "a", "Run?", choices, null, resolved = true))
    assertNull(threadNow(thread(ThreadState.WORKING), dismissed))
    // One that was allowed runs.
    val allowed = listOf(user, call("a", "make", ToolStatus.RUNNING), TranscriptItem.Permission("p", "a", "Run?", choices, "allow", resolved = true))
    assertEquals(ThreadNow.Running("make", now - 7 * minute), threadNow(thread(ThreadState.WORKING), allowed))
  }

  @Test
  fun `what a dev command may say of the bar names no command`() {
    assertEquals("Running", doingWord("Running curl secret-url · 7m"))
    assertEquals("Waiting", doingWord("Waiting for dev-app · held by “Fix paste” · 3m"))
    assertEquals("", doingWord(""))
  }
}
