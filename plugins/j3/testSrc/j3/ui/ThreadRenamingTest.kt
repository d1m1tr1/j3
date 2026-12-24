package j3.ui

import j3.agents.agentTest
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.IOException

/** Rename a thread in its place (#99): what goes into a name, and what a field does at its end. */
class ThreadRenamingTest {
  @Test
  fun `a name takes one line of 120 characters, and nothing of what is over that`() {
    assertEquals("Cart totals", nameTakes(0, "Cart totals"))
    assertEquals("Round the totals", nameTakes(0, "Round\nthe\ttotals"))
    assertEquals("ab", nameTakes(0, "a\u0007b"))
    assertEquals("x".repeat(120), nameTakes(0, "x".repeat(500)))
    assertEquals("xx", nameTakes(118, "xxxx"))
    assertEquals("", nameTakes(120, "x"))
    // Never half of a character.
    assertEquals("a", nameTakes(118, "a😀"))
    assertEquals("😀", nameTakes(118, "😀"))
  }

  private fun rig(test: suspend (ThreadStore, String, ThreadRenaming, saved: List<J3Thread>, failed: List<String>, breaks: (Boolean) -> Unit) -> Unit) = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "claude", null, "Round the totals per order").id
      store.update(id) { it.copy(firstPrompt = "Round the totals per order", finishedAt = 5, turnFinishedAt = 5) }
      val saved = ArrayList<J3Thread>()
      val failed = ArrayList<String>()
      var broken = false
      val saves = j3.threads.NameSaves(background, { of, name -> if (broken) throw IOException("no space") else store.setTitle(of, name) }, { saved += it })
      val renames = ThreadRenaming(store::get, saves) { failed += it }
      test(store, id, renames, saved, failed) { broken = it }
    }
  }

  @Test
  fun `Enter keeps the name, an empty field brings the automatic one back, and nothing else of the thread changes`() = rig { store, id, renames, saved, _, _ ->
    val before = store.get(id)!!
    val first = renames.begin(id, RenamePlace.ROW)!!
    assertEquals(listOf(id, "Round the totals per order", "Round the totals per order", RenamePlace.ROW), listOf(first.threadId, first.text, first.automatic, first.place))
    assertEquals(first, renames.now.value)
    renames.keep(first, " Cart\n totals ")!!.join()
    assertNull(renames.now.value)
    assertEquals("Cart totals", store.get(id)!!.title)
    assertEquals(before.updatedAt to before.finishedAt, store.get(id)!!.let { it.updatedAt to it.finishedAt })
    val second = renames.begin(id, RenamePlace.TAB)!!
    assertEquals("Cart totals" to "Round the totals per order", second.text to second.automatic)
    renames.keep(second, "")!!.join()
    assertEquals("Round the totals per order", store.get(id)!!.title)
    assertEquals(listOf("Cart totals", "Round the totals per order"), saved.map { it.title })
  }

  @Test
  fun `a name that nobody changed, Esc and a thread that is gone save nothing`() = rig { store, id, renames, saved, _, _ ->
    val of = renames.begin(id, RenamePlace.ROW)!!
    assertNull(renames.keep(of, of.text))
    val again = renames.begin(id, RenamePlace.ROW)!!
    renames.leave(again)
    assertNull(renames.now.value)
    assertNull(renames.begin("gone", RenamePlace.ROW))
    assertNull(store.get(id)!!.ownName, "the automatic name is still automatic")
    assertEquals(0, saved.size)
  }

  @Test
  fun `one field is open at a time, and the end of the one before does not close it`() = rig { store, id, renames, _, _, _ ->
    val other = store.create("/tmp", "claude", null, "Plan the release").id
    val first = renames.begin(id, RenamePlace.ROW)!!
    val second = renames.begin(other, RenamePlace.TAB)!!
    renames.leave(first)
    assertEquals(second, renames.now.value)
    // Enter in a field that another one has replaced comes too late.
    assertNull(renames.keep(first, "Too late"))
    assertEquals(second, renames.now.value)
  }

  @Test
  fun `a second edit of the same name is one of its own, and closes the field of a tab first`() = rig { _, id, renames, _, _, _ ->
    val first = renames.begin(id, RenamePlace.TAB)!!
    val closed = ArrayList<Renaming?>()
    renames.closeTab = { closed += renames.now.value }
    val second = renames.begin(id, RenamePlace.TAB)!!
    assertEquals(listOf<Renaming?>(first), closed)
    renames.leave(first)
    assertEquals(second, renames.now.value)
    renames.begin(id, RenamePlace.ROW)
    assertEquals(1, closed.size, "it is closed once")
  }

  /** Two windows on one thread named Totals. Its writes wait until they are let go; those of another thread do not. */
  private class Windows(scope: kotlinx.coroutines.CoroutineScope) {
    @Volatile var thread = J3Thread("t", "Totals", "/tmp", "claude", null, ThreadState.IDLE, null, 0, 0).copy(ownName = j3.threads.OwnName("Totals", "Auto"))
    val written: MutableList<String> = java.util.Collections.synchronizedList(ArrayList<String>())
    val gate = java.util.concurrent.CountDownLatch(1)
    val saves = j3.threads.NameSaves(scope, { id, name ->
      if (id == "t") check(gate.await(10, java.util.concurrent.TimeUnit.SECONDS))
      written += "$id $name"
      thread.copy(title = name.ifBlank { "Auto" }, ownName = if (name.isBlank()) null else j3.threads.OwnName(name, "Auto")).also { if (id == "t") thread = it }
    }, {})
    val one = ThreadRenaming({ thread.copy(id = it) }, saves) {}
    val two = ThreadRenaming({ thread.copy(id = it) }, saves) {}
  }

  private fun ThreadRenaming.name(typed: String, id: String = "t") = keep(begin(id, RenamePlace.ROW)!!, typed)

  @Test
  fun `the old name entered while another is being saved is saved after it, and the field begins with the one that comes`() = agentTest { background ->
    val w = Windows(background)
    w.one.name("Cart")
    val again = w.one.begin("t", RenamePlace.ROW)!!
    assertEquals("Cart", again.text)
    // Untouched it is nothing to save; the old name is.
    assertNull(w.one.keep(again, "Cart"))
    val back = w.one.name("Totals")!!
    w.gate.countDown()
    back.join()
    assertEquals(listOf("t Cart", "t Totals"), w.written.toList())
    // An empty field that waits brings the automatic name.
    assertEquals("Totals", w.one.begin("t", RenamePlace.ROW)!!.text)
  }

  @Test
  fun `a name entered over one that another window gave meanwhile is saved, and a waiting empty one begins with the automatic name`() = agentTest { background ->
    val w = Windows(background)
    val open = w.one.begin("t", RenamePlace.ROW)!!
    w.two.name("")
    assertEquals("Auto", w.two.begin("t", RenamePlace.ROW)!!.text)
    val last = w.one.keep(open, "Totals")!!
    w.gate.countDown()
    last.join()
    assertEquals(listOf("t ", "t Totals"), w.written.toList())
  }

  @Test
  fun `a save that ends while a field looks for the name is not missed`() = agentTest { background ->
    val w = Windows(background)
    var ends: (() -> Unit)? = null
    // The name is on the disk, and out of the queue, between the two looks.
    val window = ThreadRenaming({ id -> w.thread.copy(id = id).also { ends?.invoke() } }, w.saves) {}
    val job = w.one.name("Cart")!!
    ends = { ends = null; w.gate.countDown(); kotlinx.coroutines.runBlocking { job.join() } }
    val open = window.begin("t", RenamePlace.ROW)!!
    assertEquals("Cart", open.text)
    assertNull(window.keep(open, "Cart"))
    window.name("Totals")!!.join()
    assertEquals(listOf("t Cart", "t Totals"), w.written.toList())
  }

  @Test
  fun `the names of a thread are saved in the order they were given in, whatever window gave them, and another thread does not wait`() = agentTest { background ->
    val w = Windows(background)
    val names = List(20) { "Name $it" }
    val jobs = names.mapIndexed { at, name -> (if (at % 2 == 0) w.one else w.two).name(name)!! }
    val other = w.two.name("Other", id = "u")!!
    other.join()
    assertEquals(listOf("u Other"), w.written.toList())
    w.gate.countDown()
    jobs.forEach { it.join() }
    assertEquals(names.map { "t $it" }, w.written.filter { it.startsWith("t ") })
    assertEquals(null, w.saves.waiting("t"), "nothing is kept of what is done")
  }

  @Test
  fun `a name that was given is saved also when all is closed meanwhile`() = agentTest { background ->
    val app = kotlinx.coroutines.CoroutineScope(background.coroutineContext + kotlinx.coroutines.SupervisorJob())
    val w = Windows(app)
    val jobs = listOf(w.one.name("First")!!, w.one.name("Second")!!)
    app.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    w.gate.countDown()
    jobs.forEach { it.join() }
    assertEquals(listOf("t First", "t Second"), w.written.toList())
  }

  @Test
  fun `the field of a tab is let go when its edit ends`() = rig { _, id, renames, _, _, _ ->
    for (end in listOf<(Renaming) -> Unit>({ renames.leave(it) }, { renames.keep(it, "Cart") }, { renames.keep(it, it.text) })) {
      val of = renames.begin(id, RenamePlace.TAB)!!
      renames.closeTab = {}
      end(of)
      assertNull(renames.closeTab)
    }
    // The late end of an edit that was replaced lets go of nothing that is newer.
    val old = renames.begin(id, RenamePlace.TAB)!!
    renames.begin(id, RenamePlace.TAB)
    renames.closeTab = {}
    renames.leave(old)
    assertEquals(true, renames.closeTab != null)
  }

  @Test
  fun `a thread with no message has an empty field that says New thread, until it has a name of its own`() = rig { store, _, renames, _, _, _ ->
    val fresh = store.create("/tmp", "claude", null, "New thread").id
    val of = renames.begin(fresh, RenamePlace.ROW)!!
    assertEquals("" to "New thread", of.text to of.automatic)
    // One that another thread made has its title before its first message.
    assertEquals("Check the taxes", renames.begin(store.create("/tmp", "claude", null, "Check the taxes").id, RenamePlace.ROW)!!.text)
    renames.keep(renames.begin(fresh, RenamePlace.ROW)!!, "Cart totals")!!.join()
    assertEquals("Cart totals" to "New thread", renames.begin(fresh, RenamePlace.ROW)!!.let { it.text to it.automatic })
  }

  @Test
  fun `when the disk refuses the old name stays, and the line at the foot of the list says it whole`() = rig { store, id, renames, saved, failed, breaks ->
    breaks(true)
    renames.keep(renames.begin(id, RenamePlace.ROW)!!, "Cart totals")!!.join()
    assertEquals("Round the totals per order" to 0, store.get(id)!!.title to saved.size)
    assertEquals(listOf("The name could not be saved. The thread is still “Round the totals per order”."), failed)
    assertEquals(true, barMaxLines(SettleBar(RENAME_BAR, failed.single(), canUndo = false)) > 1)
    // Every thread can be renamed, a settled one too, and it stays settled.
    breaks(false)
    store.update(id) { it.copy(state = ThreadState.SETTLED) }
    renames.keep(renames.begin(id, RenamePlace.ROW)!!, "Cart totals")!!.join()
    assertEquals("Cart totals" to ThreadState.SETTLED, store.get(id)!!.let { it.title to it.state })
  }
}
