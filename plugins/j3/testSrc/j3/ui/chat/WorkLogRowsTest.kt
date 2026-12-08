package j3.ui.chat

import j3.agents.PermissionChoice
import j3.agents.ToolStatus
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WorkLogRowsTest {
  private fun run(id: String, title: String, parent: String? = null, status: ToolStatus = ToolStatus.DONE, output: String? = null) =
    TranscriptItem.ToolCall("t1-tool-$id", title, "execute", status, output, parent = parent?.let { "t1-tool-$it" })

  private val allow = listOf(PermissionChoice("allow", "Allow", true), PermissionChoice("reject", "Reject", false))

  private val items = listOf(
    run("1", "ls"), run("2", "git log"),
    TranscriptItem.AgentMessage("t1-m1", "Now the subagent."),
    TranscriptItem.ToolCall("t1-tool-agent", "Review", "other", ToolStatus.DONE),
    run("c1", "make a", parent = "agent"), run("c2", "make b", parent = "agent"), run("c3", "make c", parent = "agent", status = ToolStatus.FAILED),
    TranscriptItem.Thought("t1-th1", "Hm.\nLong thought."),
  )
  private val rows = workLog(items, "/w", "/h", 0, running = false).second

  @Test
  fun `a row is open when the user opened it, and always when it must be`() {
    assertFalse(rowOpen(emptyMap(), "k"))
    assertTrue(rowOpen(mapOf("k" to true), "k"))
    assertFalse(rowOpen(mapOf("k" to false), "k"))
    // Something in it runs or waits for the user: a click does not close it.
    assertTrue(rowOpen(mapOf("k" to false), "k", forcedOpen = true))
    assertTrue(rowOpen(emptyMap(), "k", forcedOpen = true))
  }

  @Test
  fun `finding a step opens the group and the subagent it is in, and the step itself`() {
    assertEquals(listOf("group:t1-tool-1", "t1-tool-2"), keysToOpen(rows, "t1-tool-2"))
    assertEquals(listOf("t1-tool-agent", "group:t1-tool-c1", "t1-tool-c2"), keysToOpen(rows, "t1-tool-c2"))
    assertEquals(listOf("t1-tool-agent", "t1-tool-c3"), keysToOpen(rows, "t1-tool-c3"))
    assertEquals(listOf("t1-tool-agent"), keysToOpen(rows, "t1-tool-agent"))
    assertEquals(listOf("t1-th1"), keysToOpen(rows, "t1-th1"))
    // What the agent said is on show as it is; what is not in the rows opens nothing.
    assertEquals(emptyList<String>(), keysToOpen(rows, "t1-m1"))
    assertEquals(emptyList<String>(), keysToOpen(rows, "t9-tool-1"))
  }

  @Test
  fun `an opened edit whose diff was too large says so`() {
    val edit = TranscriptItem.ToolCall("t1-tool-9", "Write big.kt", "edit", ToolStatus.DONE, diff = j3.agents.FileDiff("big.kt", null, null, tooLarge = true))
    assertEquals("This file is too large to show here.", openedStep(listOf(edit), "t1-tool-9")!!.note)
    assertNull(openedStep(listOf(run("1", "ls")), "t1-tool-1")!!.note)
  }

  @Test
  fun `an opened step has its detail and the whole text to copy`() {
    val long = "x".repeat(20_000)
    val asked = listOf(run("1", long, output = "out"), TranscriptItem.Permission("perm-1", "t1-tool-1", "Run?", allow, "allow", true))
    val opened = openedStep(asked, "t1-tool-1")!!
    assertEquals(listOf("Copy command", long, "out", "allowed by you"), listOf(opened.copyLabel, opened.command, opened.output, opened.detail.footer))
    assertEquals(8_001, opened.detail.command.length)
    val thought = openedStep(items, "t1-th1")!!
    assertEquals(listOf("Copy", "Hm.\nLong thought.", null, "Hm.\nLong thought."), listOf(thought.copyLabel, thought.command, thought.output, thought.detail.command))
    assertNull(openedStep(items, "t1-m1"))
    assertNull(openedStep(items, "nothing"))
  }

  @Test
  fun `a diff is counted once`() {
    val counts = LineCounts()
    val diff = j3.agents.FileDiff("a", "one\n", "one\ntwo\n")
    assertEquals(1 to 0, counts.of(diff))
    assertEquals(1 to 0, counts.of(diff))
    assertNull(counts.of(j3.agents.FileDiff("a", "x\n".repeat(150_000), "y\n".repeat(150_000))))
  }

  @Test
  fun `a diff that its chat lets go is not kept by the counts`() {
    val counts = LineCounts()
    var diff: j3.agents.FileDiff? = j3.agents.FileDiff("a", "one\n", "one\ntwo\n" + "x".repeat(1_000) + "\n")
    assertEquals(2 to 0, counts.of(diff!!))
    // A copy that is equal but not the same is another entry: the key is the identity.
    assertEquals(2 to 0, counts.of(diff.copy()))
    diff = null
    for (round in 0 until 50) {
      System.gc()
      if (counts.size == 0) break
      Thread.sleep(20)
    }
    assertEquals(0, counts.size)
  }

  @Test
  fun `a closed subagent still shows its steps that failed, and an open one shows all`() {
    val agent = rows.filterIsInstance<WorkRow.Agent>().single()
    assertEquals(listOf("t1-tool-c3"), childrenShown(agent, open = false).map { (it as WorkRow.Step).line.key })
    assertEquals(agent.children, childrenShown(agent, open = true))
  }

  @Test
  fun `a long note goes on a line of its own, so the target and the link to the diff keep their room`() {
    assertFalse(noteOnOwnLine(null))
    assertFalse(noteOnOwnLine("needs you"))
    assertFalse(noteOnOwnLine("allowed"))
    assertFalse(noteOnOwnLine("rejected by you"))
    assertTrue(noteOnOwnLine("allowed automatically · Auto-accept edits"))
    assertTrue(noteOnOwnLine("Yes, and do not ask again"))
  }
}
