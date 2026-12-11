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
  fun `an opened edit and an opened read list their files, and the diff stands on its own file`() {
    val diff = j3.agents.FileDiff("/w/src/a.kt", "one\ntwo\nthree\n", "one\n2\nthree\nfour\n")
    fun files(item: TranscriptItem.ToolCall, counts: (j3.agents.FileDiff) -> Pair<Int, Int>? = ::lineCounts) = openedStep(listOf(item), item.key, "/w", "/h", counts)!!
    val edit = TranscriptItem.ToolCall("t1-tool-9", "Edit", "edit", ToolStatus.DONE, diff = diff)
    val opened = files(edit)
    val changed = OpenedFile("src/a.kt", 2, 1, true, whole = "/w/src/a.kt")
    assertEquals(listOf(changed), opened.files)
    assertEquals(0, opened.moreFiles)
    assertEquals(listOf("Copy", "Edit", null, null, null), listOf(opened.copyLabel, opened.command, opened.output, opened.note, opened.description))
    // The same file said from the folder and in full is one file. Another file has no counts.
    assertEquals(listOf(changed.copy(whole = "src/a.kt"), OpenedFile("/etc/hosts", null, null, false)), files(edit.copy(paths = listOf("src/a.kt", "/etc/hosts"))).files)
    // Counts that are not known, and no line of a kind.
    assertEquals(changed.copy(added = null, removed = null), files(edit) { null }.files.single())
    assertEquals(changed.copy(added = 3, removed = null), files(edit) { 3 to 0 }.files.single())
    for (kind in listOf("read", "delete", "move")) {
      val item = TranscriptItem.ToolCall("t1-tool-8", "x", kind, ToolStatus.DONE, paths = listOf("/h/notes.md", "/w/b\u00AD.kt"))
      assertEquals(listOf("~/notes.md", "b⟨U+00AD⟩.kt"), files(item).files.map { it.path }, kind)
      // Copy has the path as the agent gave it.
      assertEquals(listOf("/h/notes.md", "/w/b\u00AD.kt"), files(item).files.map { it.whole }, kind)
    }
  }

  @Test
  fun `an opened step lists at most fifty files and counts the rest, and the file of its diff is always one of them`() {
    val paths = (1..60).map { "/w/f$it.kt" }
    val read = TranscriptItem.ToolCall("t1-tool-9", "Read", "read", ToolStatus.DONE, paths = paths)
    val opened = openedStep(listOf(read), "t1-tool-9", "/w")!!
    assertEquals(Triple(50, 10, "f1.kt"), Triple(opened.files.size, opened.moreFiles, opened.files.first().path))
    val edit = read.copy(kind = "edit", diff = j3.agents.FileDiff("/w/f60.kt", "a\n", "b\n"))
    val changed = openedStep(listOf(edit), "t1-tool-9", "/w")!!
    assertEquals(Triple(50, 10, OpenedFile("f60.kt", 1, 1, true, whole = "/w/f60.kt")), Triple(changed.files.size, changed.moreFiles, changed.files.first()))
  }

  /** The box of the one step [item], and what is done with its request. */
  private fun box(item: TranscriptItem.ToolCall, permission: TranscriptItem.Permission? = null): StepBox? =
    stepBox(openedStep(listOfNotNull(item, permission), item.key, "/w", "/h")!!)

  @Test
  fun `an opened file step has no box that only says its title again`() {
    fun file(title: String, kind: String = "edit", output: String? = null, vararg paths: String = arrayOf("/w/docs/a.md")) =
      TranscriptItem.ToolCall("t1-tool-9", title, kind, ToolStatus.DONE, output, paths = paths.toList(), startedAt = 1, endedAt = 5)
    for (title in listOf("Write docs/a.md", "Edit `/w/docs/a.md`", "`Edit docs/a.md`", "Write a.md", "Edit", "Read File", "docs/a.md")) assertNull(box(file(title)), title)
    assertNull(box(file("Edit docs/a.md, b.kt", paths = arrayOf("docs/a.md", "/w/b.kt"))))
    // The title says more than the file: the box keeps it.
    for (title in listOf("Read docs/a.md (10 - 50)", "Move docs/a.md to b.md", "Edit c.md")) assertEquals(StepBox(title, "Copy"), box(file(title)), title)
    // No line names the file: the box is all that the row opens.
    assertEquals(StepBox("Read something", "Copy"), box(file("Read something", "read", paths = emptyArray())))
  }

  @Test
  fun `an opened file step keeps its box for an output, a note and the words of a choice, and offers no command to copy`() {
    val edit = TranscriptItem.ToolCall("t1-tool-9", "Write docs/a.md", "edit", ToolStatus.FAILED, "No space left", paths = listOf("docs/a.md"))
    assertEquals(StepBox(null, null), box(edit))
    val large = edit.copy(output = null, diff = j3.agents.FileDiff("docs/a.md", null, null, tooLarge = true))
    assertEquals(StepBox(null, null), box(large))
    // The row says `allowed`. Of a choice that stands for more, it does not say the words.
    val done = edit.copy(status = ToolStatus.DONE, output = null)
    val choices = allow + PermissionChoice("always", "Always allow writes", true, once = false)
    fun answer(id: String) = TranscriptItem.Permission("perm-9", "t1-tool-9", "Write?", choices, id, true)
    assertNull(box(done, answer("allow")))
    assertEquals(StepBox(null, null), box(done, answer("always")))
  }

  @Test
  fun `Codex on e159871bd49e - a file step whose row does not say what it did keeps its title`() {
    val ask = TranscriptItem.Permission("perm-9", "t1-tool-9", "Delete?", allow, null, false)
    fun box(status: ToolStatus, title: String = "Delete docs/a.md", permission: TranscriptItem.Permission? = null, running: Boolean = false): StepBox? {
      val items = listOfNotNull(TranscriptItem.ToolCall("t1-tool-9", title, "delete", status, paths = listOf("docs/a.md")), permission)
      val line = (workLog(items, "/w", "/h", 0, running).second.first { it is WorkRow.Step } as WorkRow.Step).line
      return stepBox(openedStep(items, "t1-tool-9", "/w", "/h")!!, named = namesAct(line))
    }
    val whole = StepBox("Delete docs/a.md", "Copy")
    // The rows say `Failed`, `Rejected`, `Interrupted` and `Waiting`.
    assertEquals(whole, box(ToolStatus.FAILED))
    assertEquals(whole, box(ToolStatus.FAILED, permission = ask.copy(chosenId = "reject", resolved = true)))
    assertEquals(whole, box(ToolStatus.RUNNING))
    assertEquals(whole, box(ToolStatus.PENDING, permission = ask, running = true))
    // The rows say `Deleted` and `Deleting`.
    assertNull(box(ToolStatus.DONE))
    assertNull(box(ToolStatus.RUNNING, running = true))
    // This title does not say it either.
    assertNull(box(ToolStatus.FAILED, title = "docs/a.md"))
  }

  @Test
  fun `only a command has a command to copy`() {
    assertEquals(StepBox("ls", "Copy command"), box(run("1", "ls")))
    assertEquals(StepBox("grep -rn a", "Copy"), box(run("1", "grep -rn a").copy(kind = "search")))
    assertEquals(StepBox("Hand back", "Copy"), box(run("1", "Hand back").copy(kind = "other")))
    assertEquals(StepBox("Hm.\nLong thought.", "Copy"), stepBox(openedStep(items, "t1-th1")!!))
  }

  @Test
  fun `the box of a command in an opened group does not say again what the line above it says`() {
    val opened = openedStep(listOf(run("1", "ls").copy(description = "Look here")), "t1-tool-1")!!
    assertEquals(StepBox("ls", "Copy command"), stepBox(opened, said = true))
    // The closed row of one command says only the command: its box says what it is for.
    assertEquals(StepBox("ls", "Copy command", description = "Look here"), stepBox(opened, said = false))
    assertNull(stepBox(openedStep(listOf(run("1", "ls")), "t1-tool-1")!!)!!.description)
  }

  @Test
  fun `an opened command says what it is for, and lists no file`() {
    val command = run("1", "ls").copy(description = "Look\u00AD here", paths = listOf("/w/a"))
    val opened = openedStep(listOf(command), "t1-tool-1", "/w")!!
    assertEquals(listOf("Look⟨U+00AD⟩ here", emptyList<OpenedFile>(), 0), listOf(opened.description, opened.files, opened.moreFiles))
    assertNull(openedStep(listOf(run("1", "ls")), "t1-tool-1")!!.description)
    assertNull(openedStep(listOf(command.copy(kind = "read")), "t1-tool-1")!!.description)
    assertEquals(emptyList<OpenedFile>() to null, openedStep(items, "t1-th1")!!.let { it.files to it.description })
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

  @Test
  fun `a group is open when the user opened it, or opened one of its steps and did not touch the group`() {
    val group = workLog(listOf(run("1", "ls"), run("2", "git log")), "/w", "/h", 0, running = false).second.single() as WorkRow.Group
    assertFalse(groupOpen(emptyMap(), group))
    assertTrue(groupOpen(mapOf(group.key to true), group))
    assertTrue(groupOpen(mapOf("t1-tool-2" to true), group))
    assertFalse(groupOpen(mapOf("t1-tool-2" to false), group))
    assertFalse(groupOpen(mapOf("t1-tool-2" to true, group.key to false), group))
    assertTrue(groupOpen(mapOf(group.key to false), group.copy(forcedOpen = true)))
  }

  @Test
  fun `a command that is open stays open when the next one makes a group of them`() {
    val toggled = mapOf("t1-tool-1" to true)
    assertEquals("t1-tool-1", (workLog(listOf(run("1", "ls")), "/w", "/h", 0, running = true).second.single() as WorkRow.Step).line.key)
    val group = workLog(listOf(run("1", "ls"), run("2", "git log")), "/w", "/h", 0, running = true).second.single() as WorkRow.Group
    assertTrue(groupOpen(toggled, group))
    assertTrue(rowOpen(toggled, group.steps[0].key))
    assertFalse(rowOpen(toggled, group.steps[1].key))
  }

  @Test
  fun `a subagent that is open stays open when there are too many of them for an open group`() {
    val agents = (1..6).map { TranscriptItem.ToolCall("t1-tool-a$it", "Task $it", "other", ToolStatus.DONE, toolName = "Agent") }
    val group = workLog(agents, "/w", "/h", 0, running = true).second.single() as WorkRow.Agents
    assertFalse(agentsOpen(emptyMap(), group))
    assertTrue(agentsOpen(mapOf("t1-tool-a2" to true), group))
    assertFalse(agentsOpen(mapOf("t1-tool-a2" to true, group.key to false), group))
  }

  @Test
  fun `a path that is too long is cut in its middle, between whole characters`() {
    assertEquals("src/a.kt", cutPath("src/a.kt", 8))
    assertEquals("src/…a.kt", cutPath("src/b/c/a.kt", 9))
    assertEquals("…", cutPath("src/a.kt", 1))
    assertEquals("…", cutPath("src/a.kt", 0))
    assertEquals("a…b", cutPath("a\uD83D\uDE00\uD83D\uDE00b", 5))
  }
}
