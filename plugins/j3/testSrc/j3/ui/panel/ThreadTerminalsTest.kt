package j3.ui.panel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class ThreadTerminalsTest {
  /** A stand-in for a terminal: where it was started, and whether it was ended. */
  private class Fake(val workDir: String) {
    var ended = 0
  }

  private val started = ArrayList<Fake>()
  private fun book() = TerminalBook({ workDir -> Fake(workDir).also { started += it } }, { it.ended++ })

  @Test
  fun `a terminal belongs to its thread, starts in the thread's folder and is the one shown`() {
    val book = book()
    assertEquals(emptyList<TerminalEntry<Fake>>(), book.of("A"))
    assertNull(book.shown("A"))
    val first = book.open("A", "/work/a", "zsh")
    val second = book.open("A", "/work/a", "zsh")
    val other = book.open("B", "/work/b", "zsh")
    assertEquals(listOf("zsh", "zsh 2"), book.of("A").map { it.name })
    assertEquals(listOf("zsh"), book.of("B").map { it.name })
    assertEquals(listOf("/work/a", "/work/a", "/work/b"), started.map { it.workDir })
    assertEquals(second, book.shown("A"))
    assertEquals(other, book.shown("B"))
    book.select("A", first.id)
    assertEquals(first, book.shown("A"))
    // A terminal of another thread cannot be picked for this one.
    book.select("A", other.id)
    assertEquals(first, book.shown("A"))
    assertEquals(setOf("A", "B"), book.threads())
  }

  @Test
  fun `a script's terminal is named after the script, with a number when the name is taken`() {
    assertEquals("Dev", terminalName("Dev", emptyList()))
    assertEquals("Dev 2", terminalName("Dev", listOf("Dev", "zsh")))
    assertEquals("Dev 3", terminalName("Dev", listOf("Dev", "Dev 2")))
    assertEquals("Terminal", terminalName("  ", emptyList()))
    assertEquals("a b", terminalName("a\nb", emptyList()))
  }

  @Test
  fun `closing a terminal ends it once and shows its neighbour`() {
    val book = book()
    val first = book.open("A", "/work/a", "zsh")
    val second = book.open("A", "/work/a", "Dev")
    val third = book.open("A", "/work/a", "Test")
    book.close("A", third.id)
    assertEquals(1, third.widget.ended)
    assertEquals(second, book.shown("A"))
    book.close("A", third.id)
    assertEquals(1, third.widget.ended)
    book.select("A", first.id)
    book.close("A", first.id)
    assertEquals(second, book.shown("A"))
    book.close("A", second.id)
    assertNull(book.shown("A"))
    assertEquals(emptySet<String>(), book.threads())
    assertEquals(listOf(1, 1, 1), started.map { it.ended })
  }

  @Test
  fun `a thread that is settled or deleted loses its terminals, and the others keep theirs`() {
    val book = book()
    book.open("A", "/work/a", "zsh")
    book.open("A", "/work/a", "Dev")
    val kept = book.open("B", "/work/b", "zsh")
    book.retain { it == "B" }
    assertEquals(emptyList<TerminalEntry<Fake>>(), book.of("A"))
    assertEquals(listOf(kept), book.of("B"))
    assertEquals(listOf(1, 1, 0), started.map { it.ended })
    // Again changes nothing.
    val before = book.revision.value
    book.retain { it == "B" }
    assertEquals(before, book.revision.value)
    book.closeAll()
    assertEquals(listOf(1, 1, 1), started.map { it.ended })
    assertEquals(emptySet<String>(), book.threads())
  }

  @Test
  fun `a terminal that cannot be started is not kept, and one that cannot be ended is still forgotten`() {
    val failing = TerminalBook<Fake>({ error("no shell") }, { })
    assertThrows(IllegalStateException::class.java) { failing.open("A", "/work/a", "zsh") }
    assertEquals(emptyList<TerminalEntry<Fake>>(), failing.of("A"))
    val stubborn = TerminalBook({ workDir -> Fake(workDir) }, { error("will not end") })
    val entry = stubborn.open("A", "/work/a", "zsh")
    stubborn.open("A", "/work/a", "Dev")
    stubborn.close("A", entry.id)
    assertEquals(listOf("Dev"), stubborn.of("A").map { it.name })
    stubborn.closeThread("A")
    assertEquals(emptyList<TerminalEntry<Fake>>(), stubborn.of("A"))
  }

  @Test
  fun `the book says when it changed`() {
    val book = book()
    val start = book.revision.value
    val entry = book.open("A", "/work/a", "zsh")
    val opened = book.revision.value
    assertEquals(true, opened > start)
    book.select("A", entry.id)
    assertEquals(opened, book.revision.value)
    book.close("A", entry.id)
    assertEquals(true, book.revision.value > opened)
  }

  @Test
  fun `a selection of the terminal becomes a fenced block labelled terminal`() {
    assertEquals("```terminal\n$ ./gradlew test\n1 test completed, 1 failed\n```\n", terminalExcerpt("$ ./gradlew test\n1 test completed, 1 failed\n\n  \n"))
    assertEquals("```terminal\na\nb\n```\n", terminalExcerpt("a\r\nb\r\n"))
    // Nothing selected, or only blank lines, is nothing to add.
    assertEquals("", terminalExcerpt(""))
    assertEquals("", terminalExcerpt(" \n\n"))
    // Blank lines inside stay, and so do spaces at the start of a line.
    assertEquals("```terminal\n  a\n\nb\n```\n", terminalExcerpt("  a\n\nb"))
  }

  @Test
  fun `the fence is longer than any run of backticks in the selection`() {
    assertEquals("````terminal\necho ```\n````\n", terminalExcerpt("echo ```"))
    assertEquals("``````terminal\n`````\n``\n``````\n", terminalExcerpt("`````\n``"))
  }

  @Test
  fun `a long selection is cut at 200 lines and says how many are left out`() {
    val long = (1..250).joinToString("\n") { "line $it" }
    val lines = terminalExcerpt(long).lines()
    assertEquals("```terminal", lines.first())
    assertEquals("line 200", lines[200])
    assertEquals("… 50 more lines", lines[201])
    assertEquals("```", lines[202])
    assertEquals("… 1 more line", terminalExcerpt((1..201).joinToString("\n") { "x" }).lines()[201])
  }

  @Test
  fun `a selection of very long lines is cut by characters too, and only what is kept sets the fence`() {
    val wide = terminalExcerpt("x".repeat(100_000))
    assertEquals(true, wide.length < 2_200)
    assertEquals(true, wide.lines()[1].endsWith("…"))
    val many = terminalExcerpt((1..200).joinToString("\n") { "y".repeat(1_500) })
    assertEquals(true, many.length < 21_000)
    assertEquals(true, many.contains("more lines"))
    // Backticks in lines that are left out do not make the fence longer.
    val late = terminalExcerpt((1..201).joinToString("\n") { if (it == 201) "`````````" else "z" })
    assertEquals("```terminal", late.lines().first())
    // A long run of backticks is cut with its line, and the fence is longer than what is left of it.
    val ticks = terminalExcerpt("`".repeat(5_000))
    assertEquals(true, ticks.length < 7_000)
    val fence = ticks.lines().first().removeSuffix("terminal")
    assertEquals(true, fence.length > ticks.lines()[1].takeWhile { it == '`' }.length)
  }

  @Test
  fun `a terminal starts in the folder the thread has when it starts, not in one it had a moment before`() {
    // The first turn moves the thread into its worktree while the folder is being looked at.
    val folders = ArrayDeque(listOf("/project", "/worktree", "/worktree"))
    val checked = ArrayList<String>()
    assertEquals("/worktree" to true, settledFolder({ folders.removeFirst() }) { checked += it; true })
    assertEquals(listOf("/project", "/worktree"), checked)
    assertEquals("/work/a" to false, settledFolder({ "/work/a" }) { false })
    assertNull(settledFolder({ null }) { true })
    // A folder that never stays the same is given up on.
    var turn = 0
    assertNull(settledFolder({ "/moving/${turn++}" }) { true })
  }

  @Test
  fun `a terminal whose shell is still starting is ended only when the shell can be ended with it`() {
    assertEquals(true, endsAtOnce(connected = true, shownOnce = true, projectGone = false))
    // Never shown: no shell was asked for.
    assertEquals(true, endsAtOnce(connected = false, shownOnce = false, projectGone = false))
    assertEquals(false, endsAtOnce(connected = false, shownOnce = true, projectGone = false))
    assertEquals(true, endsAtOnce(connected = false, shownOnce = true, projectGone = true))
  }

  @Test
  fun `a shell that arrives after its terminal is gone is closed, and so is one that was there`() {
    val closed = ArrayList<String>()
    // The terminal ended first: after the wait, or with the project.
    val late = ShellEnd<String> { closed += it }
    late.terminalGone()
    assertEquals(emptyList<String>(), closed)
    late.arrived("late shell")
    assertEquals(listOf("late shell"), closed)
    // The shell first: it is closed when the terminal goes, once.
    val early = ShellEnd<String> { closed += it }
    early.arrived("early shell")
    assertEquals(listOf("late shell"), closed)
    early.terminalGone()
    early.terminalGone()
    assertEquals(listOf("late shell", "early shell"), closed)
    // A shell that cannot be closed does not stop whoever ended the terminal.
    val stubborn = ShellEnd<String> { error("will not close") }
    stubborn.terminalGone()
    stubborn.arrived("x")
  }

  @Test
  fun `to list the terminals of every thread, or of one thread again, starts and ends nothing and moves no terminal`() {
    val book = book()
    val a = book.open("A", "/work/a", "zsh · a")
    val b = book.open("B", "/work/b", "zsh · b")
    val ofProject = book.open(j3.ui.windows.projectOwner("/p/s"), "/p/s", "zsh · s")
    val projects = mapOf("A" to "/p/j3", "B" to "/p/s")
    fun listed(front: String?, all: Boolean) =
      j3.ui.windows.shownOwners(book.threads().toList(), front, all) { j3.ui.windows.ownerProject(it) ?: projects[it] }.flatMap { owner -> book.of(owner) }
    assertEquals(listOf(a), listed("A", all = false))
    assertEquals(listOf(a, b, ofProject), listed("A", all = true))
    assertEquals(listOf(b), listed("B", all = false))
    assertEquals(listOf(ofProject), listed(j3.ui.windows.projectOwner("/p/s"), all = false))
    assertEquals(emptyList<TerminalEntry<Fake>>(), listed(null, all = false))
    // Three terminals were started, each in its folder, and none was ended or started again.
    assertEquals(listOf("/work/a", "/work/b", "/p/s"), started.map { it.workDir })
    assertEquals(listOf(0, 0, 0), started.map { it.ended })
    assertEquals("A", book.ownerOf(a.id))
    assertEquals(j3.ui.windows.projectOwner("/p/s"), book.ownerOf(ofProject.id))
    assertNull(book.ownerOf(999))
  }

  @Test
  fun `a terminal starts in the real folder, when that is a folder inside the folder of its owner`() {
    assertEquals(StartFolder.Start("/p/app"), startFolder("/p/app", real = "/p/app", isDir = true, ownerReal = "/p/app"))
    assertEquals(StartFolder.Start("/p/app/backend"), startFolder("/p/app/backend", real = "/p/app/backend", isDir = true, ownerReal = "/p/app"))
    // A link that stays inside: the shell starts where the link leads.
    assertEquals(StartFolder.Start("/p/app/real"), startFolder("/p/app/link", real = "/p/app/real", isDir = true, ownerReal = "/p/app"))
  }

  @Test
  fun `no terminal starts in a folder that is gone, that is a file, or that leads outside its owner`() {
    assertEquals(StartFolder.Refused("backend is gone"), startFolder("/p/app/backend", real = null, isDir = false, ownerReal = "/p/app"))
    assertEquals(StartFolder.Refused("backend is gone"), startFolder("/p/app/backend", real = "/p/app/backend", isDir = false, ownerReal = "/p/app"))
    assertEquals(StartFolder.Refused("backend now leads outside app"), startFolder("/p/app/backend", real = "/elsewhere", isDir = true, ownerReal = "/p/app"))
    // A folder beside the owner whose name only begins like it is outside too.
    assertEquals(StartFolder.Refused("backend now leads outside app"), startFolder("/p/app/backend", real = "/p/app-old/backend", isDir = true, ownerReal = "/p/app"))
    // The owner itself is gone.
    assertEquals(StartFolder.Refused("app is gone"), startFolder("/p/app", real = null, isDir = false, ownerReal = null))
    assertEquals(StartFolder.Refused("backend is gone"), startFolder("/p/app/backend", real = "/p/app/backend", isDir = true, ownerReal = null))
  }

  @Test
  fun `a project that is removed ends its terminals, and a start that is still on its way is dropped`() {
    val ended = ArrayList<String>()
    val book = TerminalBook<String>({ it }, { ended += it })
    val owner = j3.ui.windows.projectOwner("/p/app")
    book.open(owner, "/p/app", "zsh")
    book.open("thread-1", "/p/other", "zsh")
    fun alive(projects: Set<String>, id: String) = ownerAlive(id, projects, threadThere = id == "thread-1", settled = false, deleting = false)
    book.retain { alive(setOf("/p/app"), it) }
    assertEquals(emptyList<String>(), ended)
    book.retain { alive(emptySet(), it) }
    assertEquals(listOf("/p/app"), ended)
    assertEquals(setOf("thread-1"), book.threads())
    // A start that was asked for before the project went asks again before it opens anything.
    org.junit.jupiter.api.Assertions.assertFalse(alive(emptySet(), owner))
    // A thread ends as before: settled, deleted, or gone.
    org.junit.jupiter.api.Assertions.assertFalse(ownerAlive("t", emptySet(), threadThere = true, settled = true, deleting = false))
    org.junit.jupiter.api.Assertions.assertFalse(ownerAlive("t", emptySet(), threadThere = true, settled = false, deleting = true))
    org.junit.jupiter.api.Assertions.assertFalse(ownerAlive("t", emptySet(), threadThere = false, settled = false, deleting = false))
  }

  @Test
  fun `after the thread of the selected terminal settles, the terminal of the thread in front comes to the front`() {
    // The tab that was in front before the tabs were made to fit is gone: whatever tab the window picked by itself is not the user's choice.
    assertEquals(2, j3.ui.windows.terminalToFront(all = true, selected = selectedBefore(9, listOf(1, 2, 7)), wanted = 2, listed = listOf(1, 2, 7)))
    assertEquals(9, selectedBefore(9, listOf(1, 9)))
    org.junit.jupiter.api.Assertions.assertNull(selectedBefore(null, listOf(1)))
  }

  @Test
  fun `a shell that reports another folder is ended only when the folder it was started in is gone`() {
    org.junit.jupiter.api.Assertions.assertTrue(startedElsewhere("/Users/me", "/p/app", provenThere = false))
    org.junit.jupiter.api.Assertions.assertFalse(startedElsewhere("/Users/me", "/p/app", provenThere = true))
    org.junit.jupiter.api.Assertions.assertFalse(startedElsewhere("/p/app", "/p/app", provenThere = false))
    org.junit.jupiter.api.Assertions.assertFalse(startedElsewhere(null, "/p/app", provenThere = false))
  }

  @Test
  fun `the folder a shell was started in is still there only while its real path is the same`() {
    org.junit.jupiter.api.Assertions.assertTrue(stillProven("/p/app/backend", "/p/app/backend"))
    // Replaced by a link that leads elsewhere: a folder is there, and it is not the one that was looked at.
    org.junit.jupiter.api.Assertions.assertFalse(stillProven("/elsewhere", "/p/app/backend"))
    org.junit.jupiter.api.Assertions.assertFalse(stillProven(null, "/p/app/backend"))
    // The shell is started at once, in the moment after the look, and not when its tab is first drawn.
    org.junit.jupiter.api.Assertions.assertFalse(SHELL_START_WAITS_FOR_TAB)
  }

  @Test
  fun `a terminal that is asked for is said again until the window shows it`() {
    val book = TerminalBook<String>({ it }, {})
    val first = book.open("a", "/x", "one")
    val second = book.open("a", "/x", "two")
    val before = book.revision.value
    // It is the picked one already, and is asked for all the same.
    book.ask("a", second.id)
    assertEquals(before + 1, book.revision.value)
    assertEquals(null, book.takeAsked(listOf(first.id)))
    assertEquals(second.id, book.takeAsked(listOf(first.id, second.id)))
    assertEquals(null, book.takeAsked(listOf(first.id, second.id)))
    book.ask("b", first.id)
    assertEquals(null, book.takeAsked(listOf(first.id, second.id)))
  }
}
