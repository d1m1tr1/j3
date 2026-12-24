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
      val renames = ThreadRenaming(background, store::get, { of, name -> if (broken) throw IOException("no space") else store.setTitle(of, name) }, { saved += it }, { _, words -> failed += words })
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

  @Test
  fun `of two names given one after the other the second stays`() = withTempHome {
    agentTest { background ->
      val thread = J3Thread("t", "Totals", "/tmp", "claude", null, ThreadState.IDLE, null, 0, 0)
      val written = java.util.Collections.synchronizedList(ArrayList<String>())
      val renames = ThreadRenaming(background, { thread }, { _, name -> if (name == "First") Thread.sleep(200); written += name; null }, {}, { _, _ -> })
      val one = renames.keep(renames.begin("t", RenamePlace.ROW)!!, "First")!!
      val two = renames.keep(renames.begin("t", RenamePlace.ROW)!!, "Second")!!
      one.join()
      two.join()
      assertEquals(listOf("First", "Second"), written.toList())
    }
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
