package j3.ui.chat

import j3.actions.CommandKind
import j3.actions.EvidenceState
import j3.actions.ProjectScript
import j3.actions.RunEnd
import j3.agents.PermissionChoice
import j3.agents.ToolStatus
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class EvidenceCardTest {
  private val pattern = "finished with (\\d+) passing.* (\\d+) failing"
  private val scripts = listOf(
    ProjectScript("Test", "./bazel.cmd test //x", kind = CommandKind.TEST, summary = pattern),
    ProjectScript("Build", "make all", kind = CommandKind.BUILD), ProjectScript("Lint", "tools/lint.sh", kind = CommandKind.LINT), ProjectScript("dev", "npm run dev"),
  )
  private val choices = listOf(PermissionChoice("allow", "Allow", true), PermissionChoice("reject", "Reject", false))

  private fun call(key: String, title: String, status: ToolStatus = ToolStatus.DONE, exit: Int? = 0, output: String? = null, ms: Long? = 581_000, kind: String = "execute", interrupted: Boolean = false) =
    TranscriptItem.ToolCall(key, title, kind, status, output, startedAt = 1_000, endedAt = ms?.let { 1_000 + it }, exitCode = exit, interrupted = interrupted)

  private fun user(turn: Int) = TranscriptItem.UserMessage("t$turn-u", "go")

  @Test
  fun `the command of a call is its title, as agents write it`() {
    assertEquals(CommandKind.TEST, declaredFor(call("a", "./bazel.cmd test //x"), scripts)?.kind)
    assertEquals(CommandKind.TEST, declaredFor(call("a", "`./bazel.cmd test //x`"), scripts)?.kind)
    assertEquals(CommandKind.BUILD, declaredFor(call("a", "Run make all"), scripts)?.kind)
    assertEquals(CommandKind.LINT, declaredFor(call("a", " tools/lint.sh\n"), scripts)?.kind)
    // Nothing that only looks like one, no command without a kind, and no call that is no command.
    assertNull(declaredFor(call("a", "./bazel.cmd test //x && echo done"), scripts))
    assertNull(declaredFor(call("a", "cd sub && make all"), scripts))
    assertNull(declaredFor(call("a", "npm run dev"), scripts))
    assertNull(declaredFor(call("a", "make all", kind = "read"), scripts))
    assertNull(declaredFor(call("a", "make all"), listOf(ProjectScript("Build", "make all"))))
    assertNull(declaredFor(call("a", "x".repeat(5_000)), scripts))
  }

  @Test
  fun `what j3 saw of a call is its exit code, its own time and the counted line of its output`() {
    val test = declaredFor(call("a", "./bazel.cmd test //x"), scripts)!!
    val counts = EvidenceCounts()
    val output = "building\nTest cases: finished with 2639 passing, 0 skipped and 0 failing out of 2639\n"
    val passed = toolEvidence(call("a", "./bazel.cmd test //x", output = output), test, RunEnd.ENDED, 9_000_000, counts)
    assertEquals(listOf(EvidenceState.ENDED, "2,639 passing · 0 failing", 581_000L, true), listOf(passed.state, passed.result, passed.tookMs, passed.counted))
    // A running one takes its time from the call and the clock, and counts nothing yet.
    val running = toolEvidence(call("a", "./bazel.cmd test //x", ToolStatus.RUNNING, exit = null, output = output, ms = null), test, RunEnd.RUNNING, 43_000, counts)
    assertEquals(listOf(EvidenceState.RUNNING, "running", 42_000L, false), listOf(running.state, running.result, running.tookMs, running.counted))
    // A call with no time of its end says none.
    assertEquals(-1L, toolEvidence(call("a", "make all", ms = null), declaredFor(call("a", "make all"), scripts)!!, RunEnd.ENDED, 43_000, counts).tookMs)
    // How a call stands: an open one runs only while its turn does.
    assertEquals(RunEnd.RUNNING, runEndOf(call("a", "make all", ToolStatus.RUNNING, exit = null), null, live = true))
    assertEquals(RunEnd.STOPPED, runEndOf(call("a", "make all", ToolStatus.RUNNING, exit = null), null, live = false))
    assertEquals(RunEnd.STOPPED, runEndOf(call("a", "make all", ToolStatus.FAILED, exit = null, interrupted = true), null, live = false))
    assertEquals(RunEnd.FAILED, runEndOf(call("a", "make all", exit = 2), null, live = false))
    assertNull(runEndOf(call("a", "make all"), TranscriptItem.Permission("p", "a", "Run?", choices, "reject", resolved = true), live = false))
  }

  @Test
  fun `the block Now lists the last result of each declared kind in the thread`() {
    val output = "Test cases: finished with 12 passing, 0 skipped and 1 failing\n"
    val items = listOf(
      user(1), call("t1-a", "./bazel.cmd test //x", output = output, exit = 3, ms = 552_000),
      user(2), call("t2-a", "`./bazel.cmd test //x`", output = "Test cases: finished with 13 passing, 0 skipped and 0 failing\n"), call("t2-b", "make all", ms = 1_443_000),
      call("t2-c", "npm run dev"),
    )
    val rows = evidenceRows(items, scripts, 9_000_000, live = false, counts = EvidenceCounts())
    assertEquals(listOf("Test|13 passing|9m 41s · turn 2", "Build|exit 0|24m · turn 2", "Lint|not run in this thread|"), rows.map { "${it.kind.label}|${it.result}|${it.dim}" })
    assertEquals(listOf(EvidenceState.ENDED, EvidenceState.ENDED, null), rows.map { it.evidence?.state })
    // A project that declares no kind has no rows; one that declares one has that one.
    assertEquals(emptyList<Any>(), evidenceRows(items, listOf(ProjectScript("dev", "npm run dev")), 9_000_000, live = false))
    assertEquals(listOf("Lint"), evidenceRows(items, listOf(ProjectScript("Lint", "tools/lint.sh", kind = CommandKind.LINT)), 9_000_000, live = false).map { it.kind.label })
    // A run that still goes, in the turn that runs; the same call when no turn runs was stopped.
    val live = items + listOf(user(3), call("t3-a", "tools/lint.sh", ToolStatus.RUNNING, exit = null, ms = null))
    assertEquals("running", evidenceRows(live, scripts, 43_000, live = true, counts = EvidenceCounts()).last().result)
    assertEquals("stopped", evidenceRows(live, scripts, 43_000, live = false, counts = EvidenceCounts()).last().result)
    // A command that was refused, or still waits to be allowed, ran nothing.
    val asked = items + listOf(call("t2-d", "tools/lint.sh", ToolStatus.PENDING, exit = null, ms = null), TranscriptItem.Permission("p", "t2-d", "Run?", choices))
    assertEquals("not run in this thread", evidenceRows(asked, scripts, 43_000, live = true, counts = EvidenceCounts()).last().result)
    val refused = items + listOf(call("t2-d", "tools/lint.sh", ToolStatus.FAILED, exit = null, ms = null), TranscriptItem.Permission("p", "t2-d", "Run?", choices, "reject", resolved = true))
    assertEquals("not run in this thread", evidenceRows(refused, scripts, 43_000, live = false, counts = EvidenceCounts()).last().result)
  }

  @Test
  fun `a step that ran a declared command stands by itself, and stays on show when the turn is folded`() {
    val items = listOf<TranscriptItem>(call("t1-a", "ls"), call("t1-b", "./bazel.cmd test //x"), call("t1-c", "pwd"), call("t1-d", "git status"))
    val plain = workLog(items, "/w", "/h", 43_000, running = false).second
    assertEquals(1, plain.size)
    assertEquals(emptyList<WorkRow>(), outsideFold(plain))
    val rows = workLog(items, "/w", "/h", 43_000, running = false, declared = scripts).second
    assertEquals(listOf("Ran ls", "Ran ./bazel.cmd test //x|TEST", "G:Ran 2 commands"), rows.map { row ->
      when (row) {
        is WorkRow.Step -> "${row.line.verb} ${row.line.target}" + (row.line.evidence?.let { "|${it.kind}" } ?: "")
        is WorkRow.Group -> "G:${row.title}"
        else -> "?"
      }
    })
    assertEquals(listOf("t1-b"), outsideFold(rows).map { (it as WorkRow.Step).line.key })
    // A command that still waits to be allowed has no card yet; one that was refused never has one.
    val waits = listOf<TranscriptItem>(call("t1-a", "make all", ToolStatus.PENDING, exit = null, ms = null), TranscriptItem.Permission("p", "t1-a", "Run?", choices))
    assertNull((workLog(waits, "/w", "/h", 43_000, running = true, declared = scripts).second.first { it is WorkRow.Step } as WorkRow.Step).line.evidence)
    // How the card of a step stands is read from its call.
    assertEquals(RunEnd.ENDED, evidenceEnd(items, "t1-b", running = false)?.second)
    assertNull(evidenceEnd(items, "nothing", running = false))
  }
}
