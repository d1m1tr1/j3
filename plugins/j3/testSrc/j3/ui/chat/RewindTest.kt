package j3.ui.chat

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.threads.cutIsLast
import j3.threads.visibleItems
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Going back to before a message: what is hidden, what is offered, and what the thread says about it. */
class RewindTest {
  private fun user(n: Int, checkpoint: Int? = n - 1, steer: Boolean = false, text: String = "message $n") =
    TranscriptItem.UserMessage(if (steer) "t$n-s" else "t$n-u", text, checkpoint = checkpoint, steer = steer)
  private fun agent(n: Int) = TranscriptItem.AgentMessage("t$n-m0", "answer $n")
  private fun cut(n: Int, from: String, files: Boolean = false, safety: Int? = null) = TranscriptItem.Cut("cut-$n", from, 1_000L * n, files, safety)
  private fun turns(count: Int) = (1..count).flatMap { listOf(user(it), agent(it)) }
  private fun keys(items: List<TranscriptItem>) = items.map { it.key }

  private fun thread(worktree: String? = "/w/tree", base: String? = "abc1234", state: ThreadState = ThreadState.IDLE) =
    J3Thread("id", "title", "/p/project", "replay", null, state, null, 0, 0, worktreePath = worktree, baseCommit = base)

  @Test
  fun `a cut hides everything from its message up to itself, and stays as one line`() {
    val items = turns(3) + cut(1, "t2-u")
    assertEquals(listOf("t1-u", "t1-m0", "cut-1"), keys(visibleItems(items)))
    // What comes after the cut is shown.
    assertEquals(listOf("t1-u", "t1-m0", "cut-1", "t4-u", "t4-m0"), keys(visibleItems(items + user(4) + agent(4))))
    // No cut: the very same list.
    val plain = turns(2)
    assertTrue(visibleItems(plain) === plain)
  }

  @Test
  fun `two cuts each hide their own part, and a later cut further back hides the earlier one`() {
    val first = turns(3) + cut(1, "t3-u") + listOf(user(4), agent(4), user(5), agent(5))
    assertEquals(listOf("t1-u", "t1-m0", "t2-u", "t2-m0", "cut-1", "t4-u", "t4-m0", "cut-2"), keys(visibleItems(first + cut(2, "t5-u"))))
    assertEquals(listOf("t1-u", "t1-m0", "cut-2"), keys(visibleItems(first + cut(2, "t2-u"))))
  }

  @Test
  fun `a cut that is undone is a marker removed, and a cut whose message is gone hides nothing`() {
    val items = turns(3) + cut(1, "t2-u")
    assertEquals(keys(turns(3)), keys(visibleItems(items.filter { it.key != "cut-1" })))
    assertEquals(keys(turns(2)) + "cut-9", keys(visibleItems(turns(2) + cut(9, "t7-u"))))
  }

  @Test
  fun `a cut can be undone until something that is not its own follows it`() {
    val items = turns(2) + cut(1, "t2-u")
    assertTrue(cutIsLast(items, "cut-1"))
    assertTrue(cutIsLast(items + TranscriptItem.Notice("cut-1-n", "The agent starts a new session from here.", false), "cut-1"))
    assertFalse(cutIsLast(items + user(3), "cut-1"))
    assertFalse(cutIsLast(items + TranscriptItem.Notice("mode-1", "something else", false), "cut-1"))
    assertFalse(cutIsLast(items, "cut-7"))
    assertFalse(cutIsLast(turns(2), "t1-u"))
  }

  @Test
  fun `the offer counts the later turns and the files that would go back`() {
    val items = turns(3) + user(3, steer = true)
    assertEquals(RewindOffer(2, true, null, 4), rewindOffer(thread(), items, "t1-u", 4, scratch = false))
    assertEquals(RewindOffer(0, true, null, 0), rewindOffer(thread(), items, "t3-u", 0, scratch = false))
  }

  @Test
  fun `no offer while a turn runs, for a message that is cut, for a steered one and for what is not a message`() {
    val items = turns(3) + user(3, steer = true)
    // What was said in the terminal is in the text for the new session, when the line stays.
    val visit = TranscriptItem.Visit("visit-1", "claude", 1, 2)
    val at = items.indexOfFirst { it.key == "t3-u" }
    val stays = rewindOffer(thread(), items.take(at) + visit + items.drop(at), "t3-u", 0, scratch = false)!!
    assertTrue(stays.terminal && rewindDialog(stays).body.endsWith(" What was said in the terminal is in it as far as j3 could read it."))
    val goes = rewindOffer(thread(), items + visit, "t3-u", 0, scratch = false)!!
    assertTrue(!goes.terminal && "terminal" !in rewindDialog(goes).body)
    assertNull(rewindOffer(thread(state = ThreadState.WORKING), items, "t1-u", 4, scratch = false))
    assertNull(rewindOffer(thread(state = ThreadState.WAITING), items, "t1-u", 4, scratch = false))
    assertNull(rewindOffer(thread(), items + cut(1, "t2-u"), "t2-u", 4, scratch = false))
    assertNull(rewindOffer(thread(), items + cut(1, "t2-u"), "t3-u", 4, scratch = false))
    assertNull(rewindOffer(thread(), items, "t3-s", 4, scratch = false))
    assertNull(rewindOffer(thread(), items, "t1-m0", 4, scratch = false))
    assertNull(rewindOffer(thread(), items, "nothing", 4, scratch = false))
  }

  @Test
  fun `the files cannot go back for each reason, and the offer says which`() {
    val items = turns(2) + user(3, checkpoint = null) + agent(3)
    fun why(thread: J3Thread, key: String = "t1-u", changed: Int? = 4, scratch: Boolean = false) = rewindOffer(thread, items, key, changed, scratch)!!.also { assertFalse(it.canRestoreFiles) }.whyNot
    assertEquals("Not for a thread without a project: it has no snapshots", why(thread(worktree = null, base = null), scratch = true))
    assertEquals("This thread's folder is not a git repository, so it has no snapshots", why(thread(worktree = null, base = null)))
    assertEquals("Only for threads that work in their own worktree", why(thread(worktree = null)))
    assertEquals("This message has no snapshot", why(thread(), key = "t3-u"))
    assertEquals("The snapshot for this message is no longer kept", why(thread(), changed = null))
    // The conversation can go back all the same.
    assertEquals(2, rewindOffer(thread(worktree = null), items, "t1-u", null, scratch = false)!!.laterTurns)
  }

  @Test
  fun `the dialog says what goes and what the files option does`() {
    val two = rewindDialog(RewindOffer(2, true, null, 4))
    assertEquals("Go back to before this message?", two.title)
    assertEquals(
      "The conversation is cut back to this point and the message returns to the box for editing. 2 later turns are removed from the conversation. " +
      "The agent starts a new session and is given the conversation that is kept as text.", two.body)
    assertEquals("4 files return to how they were before this message. What is undone is kept as a snapshot and can be restored. " +
                 "Only files in the thread's folder go back: nothing the agent ran, committed or pushed is undone.", two.restoreNote)
    assertTrue(two.restoreEnabled)
    val one = rewindDialog(RewindOffer(1, true, null, 1))
    assertTrue("1 later turn is removed from the conversation." in one.body)
    assertTrue(one.restoreNote.startsWith("1 file returns to how it was before this message."))
    val none = rewindDialog(RewindOffer(0, true, null, 0))
    assertTrue("The agent's answer to it is removed from the conversation." in none.body)
    assertEquals("The files are as they were before this message: there is nothing to put back.", none.restoreNote)
    assertFalse(none.restoreEnabled)
    val no = rewindDialog(RewindOffer(0, false, "Only for threads that work in their own worktree", 0))
    assertEquals("Only for threads that work in their own worktree.", no.restoreNote)
    assertFalse(no.restoreEnabled)
  }

  @Test
  fun `the line of a cut names the message, says what happened to the files, and offers Undo while it can`() {
    val long = user(2, text = "Also rename the column to expires_at and then update every caller of it\nsecond line")
    val items = listOf(user(1), agent(1), long, agent(2))
    val kept = cut(1, "t2-u")
    assertEquals(CutLine("Went back to before “Also rename the column to expires_at and…”. Files kept as they are.", true), cutLine(items + kept, kept, running = false))
    val restored = cut(2, "t1-u", files = true, safety = 3)
    assertEquals(CutLine("Went back to before “message 1”. Files put back to how they were then.", true), cutLine(items + restored, restored, running = false))
    assertFalse(cutLine(items + kept + user(3), kept, running = false).canUndo)
    assertFalse(cutLine(items + kept, kept, running = true).canUndo)
    // A message that is no longer in the transcript.
    val lost = cut(3, "t9-u")
    assertEquals("Went back to an earlier message. Files kept as they are.", cutLine(items + lost, lost, running = false).text)
  }
}
