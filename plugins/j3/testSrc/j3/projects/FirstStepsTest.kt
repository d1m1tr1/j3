package j3.projects

import j3.permissions.PermissionMode
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class FirstStepsTest {
  private fun thread(id: String, project: String, started: Boolean = false) = J3Thread(
    id, "New thread", project, "replay", null, ThreadState.IDLE, sessionId = if (started) "s-$id" else null, createdAt = 1, updatedAt = 1,
    permissionMode = PermissionMode.SUPERVISED, finishedAt = if (started) 2 else null,
  )

  @Test
  fun `a project has no thread yet until its first thread starts, and keeps one after that thread is deleted`() = withTempHome { home ->
    val steps = FirstSteps(home.resolve("first-steps.json"))
    assertTrue(steps.hasNoThreadYet("/p/a", emptyList()))
    // An empty thread, the tab of the form, is no thread yet.
    assertTrue(steps.hasNoThreadYet("/p/a", listOf(thread("t1", "/p/a"))))
    // A thread of another project changes nothing.
    assertTrue(steps.hasNoThreadYet("/p/a", listOf(thread("t2", "/p/b", started = true))))
    assertFalse(steps.hasNoThreadYet("/p/a", listOf(thread("t1", "/p/a", started = true))))
    // The thread is deleted: the project has had its first thread all the same.
    assertFalse(steps.hasNoThreadYet("/p/a", emptyList()))
    assertFalse(FirstSteps(home.resolve("first-steps.json")).hasNoThreadYet("/p/a", emptyList()))
  }

  @Test
  fun `a first message marks the project at once, before anybody looks`() = withTempHome { home ->
    val steps = FirstSteps(home.resolve("first-steps.json"))
    steps.markStarted("/p/a")
    assertFalse(steps.hasNoThreadYet("/p/a", emptyList()))
    assertTrue(steps.hasNoThreadYet("/p/b", emptyList()))
  }

  @Test
  fun `a file that cannot be read says the project may have had its thread, the block is not drawn`() = withTempHome { home ->
    val file = home.resolve("first-steps.json")
    Files.writeString(file, "{ not json")
    assertFalse(FirstSteps(file).hasNoThreadYet("/p/a", emptyList()))
    // And the file is left as it is: nothing is written over what could not be read.
    FirstSteps(file).markStarted("/p/a")
    assertEquals("{ not json", Files.readString(file))
  }

  @Test
  fun `when a project was added is the time of its newest add`() = withTempHome { home ->
    val steps = FirstSteps(home.resolve("first-steps.json"))
    assertNull(steps.addedAt("/p/a"))
    steps.added("/p/a", 100)
    // Removed and added again: the line says this add.
    steps.added("/p/a", 200)
    assertEquals(200L, steps.addedAt("/p/a"))
  }

  @Test
  fun `the added line says how long ago, with the home as a tilde`() {
    assertEquals("Added just now", addedWhen(1_000, 31_000))
    assertEquals("Added just now", addedWhen(0, 59_000))
    assertEquals("Added 1 minute ago", addedWhen(0, 60_000))
    assertEquals("Added 5 minutes ago", addedWhen(0, 5 * 60_000))
    assertEquals("Added 2 hours ago", addedWhen(0, 2 * 3_600_000))
    assertEquals("Added 3 days ago", addedWhen(0, 3 * 86_400_000L))
    assertEquals("~/GolandProjects/sintick", homeAsTilde("/Users/me/GolandProjects/sintick", "/Users/me"))
    assertEquals("/Users/meet/x", homeAsTilde("/Users/meet/x", "/Users/me"))
    assertEquals("~", homeAsTilde("/Users/me", "/Users/me"))
  }

  @Test
  fun `two asks for the tab of a project, one quickly after the other, make one tab and bring it forward twice`() = runBlocking {
    val made = ArrayList<String>()
    val opened = ArrayList<String>()
    val creating = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val threads = ArrayList<J3Thread>()
    val tabs = FirstTab(
      openTabs = { threads.map { it.id } },
      threadOf = { id -> threads.firstOrNull { it.id == id } },
      isEmpty = { true },
      create = { project ->
        creating.complete(Unit)
        release.await()
        thread("t${made.size + 1}", project).also { made += it.id; threads += it }.id
      },
      open = { id, wanted -> if (wanted()) { opened += id; true } else false },
    )
    val first = async { tabs.show("/p/a") }
    creating.await()
    // The second ask comes while the first tab is being made.
    val second = async { tabs.show("/p/a") }
    release.complete(Unit)
    first.await()
    second.await()
    assertEquals(listOf("t1"), made)
    assertEquals(listOf("t1", "t1"), opened)
  }

  @Test
  fun `an open tab of the project that already has a message is not the form, a new one is made`() = runBlocking {
    val threads = arrayListOf(thread("t1", "/p/a", started = true), thread("t2", "/p/b"))
    val opened = ArrayList<String>()
    val tabs = FirstTab(
      openTabs = { threads.map { it.id } }, threadOf = { id -> threads.firstOrNull { it.id == id } }, isEmpty = { id -> id != "t1" },
      create = { project -> thread("t3", project).also { threads += it }.id }, open = { id, wanted -> if (wanted()) { opened += id; true } else false },
    )
    tabs.show("/p/a")
    assertEquals(listOf("t3"), opened)
    // The empty tab of the other project is its form.
    tabs.show("/p/b")
    assertEquals(listOf("t3", "t2"), opened)
  }

  @Test
  fun `a tab no longer wanted when it would open is not opened`() = runBlocking {
    val threads = arrayListOf(thread("t1", "/p/a"))
    val opened = ArrayList<String>()
    val tabs = FirstTab(openTabs = { threads.map { it.id } }, threadOf = { id -> threads.firstOrNull { it.id == id } }, isEmpty = { true },
                        create = { error("not made") }, open = { id, wanted -> if (wanted()) { opened += id; true } else false })
    assertNull(tabs.show("/p/a") { false })
    assertTrue(opened.isEmpty())
    assertEquals("t1", tabs.show("/p/a") { true })
  }

  /** A chooser, a count of tab changes and the tabs, wired as the thread list wires them; [open] is the step on the UI thread. */
  private class Wired(val create: suspend (Wired, String) -> Unit = { _, _ -> }) {
    val chooser = j3.repos.ProjectChooser()
    var tabChanges = 0L
    val threads = ArrayList<J3Thread>()
    val log = ArrayList<String>()
    private val tabs = FirstTab(
      openTabs = { threads.map { it.id } }, threadOf = { id -> threads.firstOrNull { it.id == id } }, isEmpty = { true },
      create = { project ->
        create(this, project)
        J3Thread("t${threads.size + 1}", "New thread", project, "replay", null, ThreadState.IDLE, sessionId = null, createdAt = 1, updatedAt = 1).also { threads += it; log += "made ${it.id}" }.id
      },
      open = { id, wanted -> if (wanted()) { log += "opened $id with the chooser on ${chooser.filter.value}"; true } else false },
    )
    val opener = FirstOpener(chooser, { tabChanges }, tabs, front = { null }, picked = { log += "picked ${chooser.filter.value}" })
  }

  @Test
  fun `a folder added moves the chooser and opens its tab in one step, the chooser first`() = runBlocking {
    val w = Wired()
    val shown = w.opener.show("/p/a", w.opener.asked())
    assertEquals("t1", shown?.threadId)
    assertEquals("/p/a", w.chooser.filter.value)
    assertEquals(listOf("made t1", "picked /p/a", "opened t1 with the chooser on /p/a"), w.log)
  }

  @Test
  fun `a project picked while the folder was being added wins, no tab opens and the chooser stays on the pick`() = runBlocking {
    // The pick comes while the thread of the tab is made: between the ask and the step that would open the tab.
    val w = Wired(create = { wired, _ -> wired.chooser.pick("/p/b", front = null) })
    assertNull(w.opener.show("/p/a", w.opener.asked()))
    assertEquals("/p/b", w.chooser.filter.value)
    assertEquals(listOf("made t1"), w.log)
  }

  @Test
  fun `a tab brought to the front while the folder was being added wins too`() = runBlocking {
    val w = Wired(create = { wired, _ -> wired.tabChanges++ })
    assertNull(w.opener.show("/p/a", w.opener.asked()))
    assertNull(w.chooser.filter.value)
    assertEquals(listOf("made t1"), w.log)
  }

  @Test
  fun `a pick made before the folder was ready makes no thread at all`() = runBlocking {
    val w = Wired()
    val asked = w.opener.asked()
    w.chooser.pick("/p/b", front = null)
    assertNull(w.opener.show("/p/a", asked))
    assertTrue(w.log.isEmpty())
    assertTrue(w.threads.isEmpty())
  }

  @Test
  fun `a tab whose thread went to another project while it was being opened is not opened as this project's`() = runBlocking {
    val moved = thread("t1", "/p/a")
    var asks = 0
    val opened = ArrayList<String>()
    // The first look finds the empty tab of the project; by the step that opens it, the thread is another project's.
    val tabs = FirstTab(openTabs = { listOf("t1") }, threadOf = { if (asks++ == 0) moved else moved.copy(projectPath = "/p/b") }, isEmpty = { true },
                        create = { error("not made") }, open = { id, wanted -> if (wanted()) { opened += id; true } else false })
    assertNull(tabs.show("/p/a"))
    assertTrue(opened.isEmpty())
  }

  @Test
  fun `the line about when a project was added changes with the clock, and says when it changes next`() {
    // Under a minute: at the end of that minute. Then each minute, each hour, each day.
    assertEquals(59_000, addedChangesIn(0, 1_000))
    assertEquals(60_000, addedChangesIn(0, 60_000))
    assertEquals(30_000, addedChangesIn(0, 5 * 60_000 + 30_000))
    assertEquals(3_600_000, addedChangesIn(0, 2 * 3_600_000))
    assertEquals(1_800_000, addedChangesIn(0, 2 * 3_600_000 + 1_800_000))
    assertEquals(86_400_000, addedChangesIn(0, 3 * 86_400_000L))
    // A clock that went back: looked at again in a minute, never at once and never never.
    assertEquals(60_000, addedChangesIn(10_000, 0))
    for (now in listOf(0L, 59_999, 60_000, 3_599_999, 3_600_000, 86_399_999, 86_400_000, 90_000_000)) {
      val wait = addedChangesIn(0, now)
      assertTrue(wait in 1..86_400_000, "$now")
      // Not a moment early and not a moment late.
      assertFalse(addedWhen(0, now + wait) == addedWhen(0, now), "$now")
      assertEquals(addedWhen(0, now), addedWhen(0, now + wait - 1), "$now")
    }
  }
}
