package j3.ui.chat

import j3.sessions.HandOver
import j3.sessions.VisitRefusal
import j3.threads.J3Thread
import j3.threads.TerminalVisit
import j3.threads.TranscriptItem
import j3.threads.VisitState
import j3.ui.RowAct
import j3.ui.ThreadStatus
import j3.ui.line2
import j3.ui.menuIcon
import j3.ui.rowMenu
import j3.ui.rowSaid
import j3.ui.stateWord
import j3.ui.threadsPanelState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The words of a stay in the terminal (#30), as the board `ContinueInTerminal` has them. */
class VisitWordsTest {
  private val minute = 60_000L
  private fun thread(state: VisitState? = null, elsewhere: Boolean = false) = J3Thread(
    "t-1", "Round the cart totals", "/x/shop", "claude", null, j3.threads.ThreadState.IDLE, "s1", 0, 0, finishedAt = 10, turnFinishedAt = 10, outcome = j3.threads.TurnOutcome.DONE,
    visit = state?.let { TerminalVisit("v1", "claude", "s1", startedAt = minute, state = it, elsewhere = elsewhere) },
  )

  @Test
  fun `the menu has the entry after the new thread, with its icon, and dim with the reason`() {
    fun menu(entry: VisitEntry?) = rowMenu(thread(), unread = false, scratch = false, terminal = entry)
    val texts = menu(VisitEntry(null)).map { it.text }
    assertEquals(listOf("Settle", "Continue in New Thread", "Continue in Terminal", "Delete…"), texts.takeLast(4))
    assertEquals("terminal", menuIcon("Continue in Terminal"))
    assertNull(menu(VisitEntry(null)).single { it.act == RowAct.TERMINAL }.why)
    assertEquals("Wait until the agent has finished", menu(visitEntry(VisitRefusal.WORKING, "Claude Code")).single { it.act == RowAct.TERMINAL }.why)
    // An entry that never does anything for the thread is left out.
    for (never in listOf(VisitRefusal.AGENT, VisitRefusal.FOLDER, VisitRefusal.CLOSED)) assertNull(visitEntry(never, "Claude Code"))
    assertNull(visitEntry(null, "Claude Code", installed = false))
    assertNull(visitEntry(VisitRefusal.WORKING, "Claude Code", installed = false))
    assertEquals("Not for a review", visitEntry(VisitRefusal.REVIEW, "Claude Code")!!.why)
    assertEquals("It has no conversation yet", visitEntry(VisitRefusal.NO_SESSION, "Claude Code")!!.why)
    assertTrue(menu(null).none { it.act == RowAct.TERMINAL })
    for (refused in VisitRefusal.entries) assertFalse("{" in refusalWords(refused, "Codex"), "$refused")
  }

  @Test
  fun `the line over the box says where the thread is and for how long`() {
    val there = visitStrip(thread(VisitState.IN_TERMINAL), "Claude Code", null)!!
    assertEquals("This thread goes on in the terminal, for 12 min", there.textAt(13 * minute))
    assertEquals("This thread goes on in the terminal", there.textAt(minute + 59_000))
    assertEquals("This thread goes on in the terminal, for 1 h 5 min", there.textAt(66 * minute))
    assertEquals(listOf("Show terminal", "End and return"), there.links.map { it.words })
    assertTrue(there.locked && !there.warns)
    assertEquals(emptyList<VisitLinkWord>(), visitStrip(thread(VisitState.RETURNING), "Claude Code", null)!!.links)
    assertNull(visitStrip(thread(VisitState.BACK), "Claude Code", null))
    assertNull(visitStrip(thread(), "Claude Code", null))
  }

  @Test
  fun `the lines for what went wrong are the board's`() {
    val elsewhere = visitStrip(thread(VisitState.CANNOT_RETURN, elsewhere = true), "Claude Code", null)!!
    assertEquals("Claude Code still has this conversation open somewhere else. Close it there, then try again.", elsewhere.textAt(0))
    assertEquals(listOf("Try again"), elsewhere.links.map { it.words })
    val gone = visitStrip(thread(VisitState.CANNOT_RETURN), "Claude Code", null)!!
    assertEquals("Claude Code could not open this conversation again. Nothing was deleted.", gone.textAt(0))
    assertEquals(listOf("Try again", "Start new with the visible conversation"), gone.links.map { it.words })
    val failed = visitStrip(thread(), "Claude Code", HandOver.NotStarted("the folder is gone"))!!
    assertEquals("Claude Code did not start in the terminal. Nothing was changed.", failed.textAt(0))
    assertEquals(listOf("Show terminal", "Try again"), failed.links.map { it.words })
    assertEquals("the folder is gone", failed.tip)
    assertTrue(elsewhere.locked && gone.locked && !failed.locked)
    assertTrue(elsewhere.warns && gone.warns && failed.warns)
    assertEquals("Claude Code has not closed yet.", visitStrip(thread(), "Claude Code", HandOver.NotClosed)!!.textAt(0))
  }

  @Test
  fun `the line in the conversation says only what is known`() {
    fun line(end: Long?, files: Int?, before: Int? = 1, after: Int? = 2) = TranscriptItem.Visit("visit-v1", "claude", minute, end, files, before, after)
    assertEquals("You went on in the terminal · 12 min · 3 files changed", visitLine(line(13 * minute, 3)))
    assertEquals("You went on in the terminal · 1 file changed", visitLine(line(null, 1)))
    assertEquals("You went on in the terminal", visitLine(line(minute + 5, 0)))
    assertEquals("You went on in the terminal", visitLine(line(null, null)))
    assertTrue(showsChanges(line(null, 1)))
    assertFalse(showsChanges(line(null, 0)))
    assertFalse(showsChanges(line(null, 1, before = null)))
    assertEquals(listOf("Show 1 message", "Show 4 messages", "Hide 4 messages"), listOf(visitWord("line.show", 1), visitWord("line.show", 4), visitWord("line.hide", 4)))
  }

  @Test
  fun `the row stands under Working and says In terminal`() {
    for (state in listOf(VisitState.IN_TERMINAL, VisitState.RETURNING)) {
      val group = threadsPanelState(listOf(thread(state)), nowMs = 13 * minute).groups.single()
      assertEquals("Working", group.title)
      val row = group.rows.single()
      assertEquals(ThreadStatus.WORKING, row.status)
      assertEquals("In terminal", stateWord(row)?.word)
      assertNull(stateWord(row)?.dot, "no agent of j3 works")
      assertEquals("12m", row.time)
      assertEquals("You went on in the terminal", line2(row)?.text)
      assertTrue("In terminal" in rowSaid(row))
    }
    assertEquals("Done", threadsPanelState(listOf(thread(VisitState.BACK)), nowMs = 13 * minute).groups.single().title)
  }
}
