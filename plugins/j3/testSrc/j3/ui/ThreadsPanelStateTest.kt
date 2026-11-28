package j3.ui

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TurnOutcome
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ThreadsPanelStateTest {
  private fun thread(id: String, project: String, state: ThreadState, updatedAt: Long = 0) =
    J3Thread(id, "Title $id", project, "replay", null, state, null, 0, updatedAt)

  @Test
  fun `threads are grouped working first, then by project, then settled`() {
    val state = threadsPanelState(listOf(
      thread("A", "/x/alpha", ThreadState.WORKING),
      thread("B", "/x/alpha", ThreadState.IDLE),
      thread("C", "/x/beta", ThreadState.IDLE),
      thread("D", "/x/beta", ThreadState.SETTLED),
      thread("E", "/x/beta", ThreadState.WAITING),
    ))
    assertEquals(listOf("Working", "alpha", "beta", "Settled"), state.groups.map { it.title })
    assertEquals(listOf("A", "E"), state.groups[0].rows.map { it.threadId })
    assertEquals(listOf("Working", "Approval"), state.groups[0].rows.map { it.statusLabel })
    assertEquals(listOf("B"), state.groups[1].rows.map { it.threadId })
    assertEquals(listOf("D"), state.groups[3].rows.map { it.threadId })
    assertEquals("Settled", state.groups[3].rows.single().statusLabel)
    assertEquals("", state.groups[1].rows.single().statusLabel)
  }

  @Test
  fun `rows show the title and the agent's name`() {
    val row = threadsPanelState(listOf(thread("A", "/x/alpha", ThreadState.IDLE))).groups.single().rows.single()
    assertEquals("Title A", row.title)
    assertEquals("Replay", row.subtitle)
  }

  @Test
  fun `working rows say which project they belong to`() {
    val row = threadsPanelState(listOf(thread("A", "/x/alpha", ThreadState.WORKING))).groups.single().rows.single()
    assertEquals("alpha · Replay", row.subtitle)
  }

  @Test
  fun `threads without a project are grouped as scratch after the projects`() = j3.withTempHome { home ->
    val scratch = home.resolve("scratch/2026-11-26-abc").toString()
    val state = threadsPanelState(listOf(
      thread("S", scratch, ThreadState.IDLE),
      thread("W", scratch, ThreadState.WORKING),
      thread("B", "/x/beta", ThreadState.IDLE),
      thread("D", scratch, ThreadState.SETTLED),
    ))
    assertEquals(listOf("Working", "beta", "Scratch", "Settled"), state.groups.map { it.title })
    assertEquals(listOf("S"), state.groups[2].rows.map { it.threadId })
    // Where a row is not under its project's heading it says where it belongs; for a scratch thread that is "Scratch".
    assertEquals("Scratch · Replay", state.groups[0].rows.single().subtitle)
    assertEquals("Scratch · Replay", state.groups[3].rows.single().subtitle)
  }

  @Test
  fun `an idle row carries the lines its thread added and removed, a working row and a row without counts carry none`() {
    fun rows(vararg threads: J3Thread) = threadsPanelState(threads.toList()).groups.flatMap { it.rows }.associate { it.threadId to it.lines }
    val counted = thread("A", "/x/alpha", ThreadState.IDLE).copy(linesAdded = 48, linesRemoved = 6, branch = "j3/site-favourites")
    assertEquals(48 to 6, rows(counted)["A"])
    // The subtitle stays what it was: the counts are drawn beside it, in their own colours.
    assertEquals("j3/site-favourites · Replay", threadsPanelState(listOf(counted)).groups.single().rows.single().subtitle)
    assertEquals(null, rows(thread("A", "/x/alpha", ThreadState.IDLE))["A"])
    // Nothing changed: nothing to show.
    assertEquals(null, rows(counted.copy(linesAdded = 0, linesRemoved = 0))["A"])
    assertEquals(0 to 3, rows(counted.copy(linesAdded = 0, linesRemoved = 3))["A"])
    // While a turn runs the counts are the last turn's, and the row has the running time to show.
    assertEquals(null, rows(counted.copy(state = ThreadState.WORKING))["A"])
    assertEquals(null, rows(counted.copy(state = ThreadState.WAITING))["A"])
    assertEquals(48 to 6, rows(counted.copy(state = ThreadState.SETTLED))["A"])
    assertEquals(48 to 6, rows(counted.copy(pinned = true))["A"])
    assertEquals("+48" to "−6", linesText(48 to 6))
  }

  // --- pinned ----------------------------------------------------------------------------------------------------------

  @Test
  fun `pinned idle threads come first in a section of their own, whatever their project`() {
    val threads = listOf(
      thread("A", "/x/alpha", ThreadState.WORKING),
      thread("B", "/x/alpha", ThreadState.IDLE).copy(pinned = true),
      thread("C", "/x/beta", ThreadState.IDLE),
      thread("D", "/x/beta", ThreadState.IDLE).copy(pinned = true),
      thread("E", "/x/beta", ThreadState.SETTLED),
    )
    val state = threadsPanelState(threads)
    assertEquals(listOf("Pinned", "Working", "beta", "Settled"), state.groups.map { it.title })
    assertEquals(listOf("B", "D"), state.groups[0].rows.map { it.threadId })
    // Not under its project's heading, a row says where it belongs.
    assertEquals(listOf("alpha · Replay", "beta · Replay"), state.groups[0].rows.map { it.subtitle })
    assertEquals(listOf("C"), state.groups[2].rows.map { it.threadId })
    // In its own section the heading says it; the row carries no mark.
    assertEquals(listOf(false, false), state.groups[0].rows.map { it.pinMark })
    // Without a pinned thread the list is as before.
    assertEquals(listOf("Working", "alpha", "beta", "Settled"), threadsPanelState(threads.map { it.copy(pinned = false) }).groups.map { it.title })
  }

  @Test
  fun `a pinned thread that works is in Working, a settled one in Settled, and both carry the pin mark`() {
    val state = threadsPanelState(listOf(
      thread("A", "/x/alpha", ThreadState.WORKING).copy(pinned = true),
      thread("B", "/x/alpha", ThreadState.WAITING).copy(pinned = true),
      thread("C", "/x/alpha", ThreadState.SETTLED).copy(pinned = true),
      thread("D", "/x/alpha", ThreadState.SETTLED),
    ))
    assertEquals(listOf("Working", "Settled"), state.groups.map { it.title })
    assertEquals(listOf("A" to true, "B" to true), state.groups[0].rows.map { it.threadId to it.pinMark })
    assertEquals(listOf("C" to true, "D" to false), state.groups[1].rows.map { it.threadId to it.pinMark })
  }

  @Test
  fun `searching keeps the Pinned section for the pinned rows it finds`() {
    val state = threadsPanelState(listOf(
      thread("A", "/x/alpha", ThreadState.IDLE).copy(pinned = true, title = "Share links"),
      thread("B", "/x/alpha", ThreadState.IDLE).copy(pinned = true, title = "Other"),
      thread("C", "/x/alpha", ThreadState.IDLE).copy(title = "Share again"),
    ))
    val found = state.search("share")
    assertEquals(listOf("Pinned", "alpha"), found.groups.map { it.title })
    assertEquals(listOf("A"), found.groups[0].rows.map { it.threadId })
    assertEquals(listOf("Pinned"), state.search("other").groups.map { it.title })
  }

  @Test
  fun `a project called like a section of the list is a section of its own`() {
    val state = threadsPanelState(listOf(
      thread("A", "/x/Pinned", ThreadState.IDLE).copy(pinned = true),
      thread("B", "/x/Pinned", ThreadState.IDLE),
      thread("C", "/x/Settled", ThreadState.IDLE),
      thread("D", "/x/Working", ThreadState.WORKING),
      thread("E", "/x/Working", ThreadState.IDLE),
      thread("F", "/x/alpha", ThreadState.SETTLED),
    ))
    assertEquals(listOf("Pinned", "Working", "Pinned", "Settled", "Working", "Settled"), state.groups.map { it.title })
    // What the list tells sections apart by, for its rows and for what is closed.
    assertEquals(state.groups.size, state.groups.map { it.id }.toSet().size, state.groups.map { it.id }.toString())
    // Closing Settled closes the section, not the project of that name.
    assertEquals(listOf("A", "D", "B", "C", "E"), shownThreadIds(state, collapsed = INITIALLY_COLLAPSED))
  }

  @Test
  fun `with one project picked, the idle pinned threads of the other projects stay on show`() {
    val threads = listOf(
      thread("A", "/x/alpha", ThreadState.IDLE),
      thread("B", "/x/beta", ThreadState.IDLE).copy(pinned = true),
      thread("C", "/x/beta", ThreadState.IDLE),
      thread("D", "/x/beta", ThreadState.WORKING).copy(pinned = true),
      thread("E", "/x/beta", ThreadState.SETTLED).copy(pinned = true),
    )
    assertEquals(listOf("A", "B"), shownInProject(threads, "/x/alpha").map { it.id })
    assertEquals(threads, shownInProject(threads, null))
    assertEquals(listOf("Pinned", "alpha"), threadsPanelState(shownInProject(threads, "/x/alpha")).groups.map { it.title })
  }

  @Test
  fun `no threads gives no groups`() {
    assertTrue(threadsPanelState(emptyList()).groups.isEmpty())
  }

  // --- status vocabulary ---------------------------------------------------------------------------------------------

  private val now = 1_800_000_000_000L
  private fun idle(change: (J3Thread) -> J3Thread = { it }) = change(thread("A", "/x/alpha", ThreadState.IDLE))

  @Test
  fun `the status of a thread comes from what it is doing and how its last turn ended`() {
    assertEquals(ThreadStatus.WORKING, threadStatus(thread("A", "/x", ThreadState.WORKING)))
    assertEquals(ThreadStatus.APPROVAL, threadStatus(thread("A", "/x", ThreadState.WAITING)))
    assertEquals(ThreadStatus.QUESTION, threadStatus(thread("A", "/x", ThreadState.WAITING).copy(question = true)))
    assertEquals(ThreadStatus.SETTLED, threadStatus(thread("A", "/x", ThreadState.SETTLED).copy(outcome = TurnOutcome.FAILED)))
    assertEquals(ThreadStatus.IDLE, threadStatus(idle()))
    assertEquals(ThreadStatus.FAILED, threadStatus(idle { it.copy(outcome = TurnOutcome.FAILED, finishedAt = 5, readAt = 9) }))
    assertEquals(ThreadStatus.DONE_UNREAD, threadStatus(idle { it.copy(outcome = TurnOutcome.DONE, finishedAt = 5, readAt = 4) }))
    assertEquals(ThreadStatus.IDLE, threadStatus(idle { it.copy(outcome = TurnOutcome.DONE, finishedAt = 5, readAt = 5) }))
    assertEquals(ThreadStatus.IDLE, threadStatus(idle { it.copy(outcome = TurnOutcome.STOPPED, finishedAt = 5, readAt = 0) }))
  }

  @Test
  fun `the thread being looked at is never unread`() {
    val done = idle { it.copy(outcome = TurnOutcome.DONE, finishedAt = 5, readAt = 0) }
    assertEquals(ThreadStatus.IDLE, threadStatus(done, selected = true))
    // A failure stays a failure whether or not it has been seen: it says what state the thread is in.
    assertEquals(ThreadStatus.FAILED, threadStatus(done.copy(outcome = TurnOutcome.FAILED), selected = true))
    val row = threadsPanelState(listOf(done), now, selectedId = "A").groups.single().rows.single()
    assertEquals("", row.statusLabel)
  }

  @Test
  fun `status words`() {
    fun label(t: J3Thread) = threadsPanelState(listOf(t), now).groups.single().rows.single().statusLabel
    assertEquals("Question", label(thread("A", "/x", ThreadState.WAITING).copy(question = true)))
    assertEquals("Done", label(idle { it.copy(outcome = TurnOutcome.DONE, finishedAt = 5) }))
    assertEquals("Failed", label(idle { it.copy(outcome = TurnOutcome.FAILED, finishedAt = 5) }))
  }

  @Test
  fun `a running thread shows how long its turn has run, an idle one how long ago it last did something`() {
    fun time(t: J3Thread) = threadsPanelState(listOf(t), now).groups.single().rows.single().time
    assertEquals("24s", time(thread("A", "/x", ThreadState.WORKING).copy(turnStartedAt = now - 24_000)))
    assertEquals("1m 12s", time(thread("A", "/x", ThreadState.WAITING).copy(turnStartedAt = now - 72_000)))
    assertEquals("", time(thread("A", "/x", ThreadState.WORKING)))
    assertEquals("7m", time(idle { it.copy(finishedAt = now - 7 * 60_000 - 30_000) }))
    assertEquals("4h", time(idle { it.copy(finishedAt = now - 4 * 3_600_000L - 100) }))
    assertEquals("1d", time(idle { it.copy(finishedAt = now - 30 * 3_600_000L) }))
    assertEquals("now", time(idle { it.copy(finishedAt = now - 5_000) }))
    // A thread that never ran a turn has nothing to date.
    assertEquals("", time(idle()))
  }

  @Test
  fun `elapsed time is short and never negative`() {
    assertEquals("0s", elapsed(-5))
    assertEquals("59s", elapsed(59))
    assertEquals("1m 0s", elapsed(60))
    assertEquals("59m 59s", elapsed(3599))
    assertEquals("1h 0m", elapsed(3600))
    assertEquals("26h 3m", elapsed(26 * 3600 + 3 * 60 + 9))
  }

  @Test
  fun `an idle row shows its branch, a failed row what went wrong`() {
    fun subtitle(t: J3Thread) = threadsPanelState(listOf(t), now).groups.single().rows.single().subtitle
    assertEquals("j3/site-favourites · Replay", subtitle(idle { it.copy(branch = "j3/site-favourites") }))
    assertEquals("Agent process exited (code 1)", subtitle(idle { it.copy(outcome = TurnOutcome.FAILED, problem = "Agent process exited (code 1)", branch = "j3/x") }))
    assertEquals("Replay", subtitle(idle { it.copy(outcome = TurnOutcome.FAILED, problem = null) }))
  }

  // --- undo after settling --------------------------------------------------------------------------------------------

  @Test
  fun `settling offers undo`() {
    assertEquals(SettleBar("A", "Settled \u201cReserve package name\u201d", canUndo = true), settleBar("A", "Reserve package name", worktreeRemoved = false))
  }

  @Test
  fun `once the worktree is gone there is nothing to undo, and the bar says why`() {
    assertEquals(
      SettleBar("A", "Settled \u201cReserve package name\u201d · worktree removed", canUndo = false),
      settleBar("A", "Reserve package name", worktreeRemoved = true),
    )
  }

  @Test
  fun `the settle bar keeps its whole text for when the line is too short for it`() {
    val title = "Move the whole of the billing module over to the new ledger and keep the old reports"
    val bar = settleBar("A", title, worktreeRemoved = false, kept = "2 uncommitted or untracked files")
    assertEquals("Settled \u201c$title\u201d · worktree kept: 2 uncommitted or untracked files", bar.full)
    assertTrue(bar.text.length < bar.full.length)
    // A text that fits is its own whole text.
    assertEquals(settleBar("A", "Short", worktreeRemoved = true).text, settleBar("A", "Short", worktreeRemoved = true).full)
  }

  @Test
  fun `a worktree that is kept is said so with the reason, and undo stays`() {
    assertEquals(
      SettleBar("A", "Settled \u201cReserve package name\u201d · worktree kept: 2 uncommitted or untracked files", canUndo = true),
      settleBar("A", "Reserve package name", worktreeRemoved = false, kept = "2 uncommitted or untracked files"),
    )
    // The full stop of a reason that is a sentence is not doubled or left hanging in the bar.
    assertEquals(
      "Settled \u201cT\u201d · worktree kept: It is a link to another place",
      settleBar("A", "T", worktreeRemoved = false, kept = "It is a link to another place.").text,
    )
  }

  @Test
  fun `news of an earlier settling does not take the bar of a later one`() {
    val a = settleBar("A", "First", worktreeRemoved = false)
    val b = settleBar("B", "Second", worktreeRemoved = false)
    val kept = settleBar("A", "First", worktreeRemoved = false, kept = "It is a link to another place.")
    assertEquals(kept, barAfter(a, kept))
    // The bar went by itself meanwhile: the news is still told.
    assertEquals(kept, barAfter(null, kept))
    // Another thread was settled meanwhile: its Undo stays.
    assertEquals(b, barAfter(b, kept))
  }

  @Test
  fun `late news never takes the place of a bar that was shown while it was looked at`() {
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
    val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
    try {
      val late = settleBar("A", "First", worktreeRemoved = true)
      val newer = settleBar("B", "Second", worktreeRemoved = false)
      repeat(20_000) { round ->
        val bars = SettleBars(scope, 60_000)
        val settlement = bars.show(settleBar("A", "First", worktreeRemoved = false))
        val start = java.util.concurrent.CyclicBarrier(2)
        val one = pool.submit { start.await(); bars.showLater(late, settlement) }
        val two = pool.submit { start.await(); bars.show(newer) }
        one.get(10, java.util.concurrent.TimeUnit.SECONDS)
        two.get(10, java.util.concurrent.TimeUnit.SECONDS)
        // Whichever came first: the Undo of the thread settled last is what stays.
        assertEquals(newer, bars.bar.value, "round $round")
      }
    }
    finally {
      pool.shutdownNow()
      scope.cancel()
    }
  }

  @Test
  fun `news of an automatic clean-up does not take the place of a newer Undo bar`() {
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
    try {
      val bars = SettleBars(scope, 60_000)
      val first = bars.show(settleBar("A", "First", worktreeRemoved = false))
      val newer = settleBar("B", "Second", worktreeRemoved = false)
      val second = bars.show(newer)
      // The clean-up of the first thread's worktree ends after the second thread was settled.
      cleanedAfterSettle(bars, first, "A", "First", removed = true, stillSettled = true)
      assertEquals(newer, bars.bar.value)
      // News of the thread whose bar is on show is shown, and only news of a removal.
      cleanedAfterSettle(bars, second, "B", "Second", removed = false, stillSettled = true)
      cleanedAfterSettle(bars, second, "B", "Second", removed = true, stillSettled = false)
      assertEquals(newer, bars.bar.value)
      cleanedAfterSettle(bars, second, "B", "Second", removed = true, stillSettled = true)
      assertEquals(settleBar("B", "Second", worktreeRemoved = true), bars.bar.value)
    }
    finally {
      scope.cancel()
    }
  }

  @Test
  fun `late news of a settling does not bring the bar back after the thread was brought back or settled again`() {
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
    try {
      val bars = SettleBars(scope, 60_000)
      val removed = settleBar("A", "First", worktreeRemoved = true)
      val first = bars.show(settleBar("A", "First", worktreeRemoved = false))
      // Undo, or Reopen.
      bars.takeAway("A")
      bars.showLater(removed, first)
      assertEquals(null, bars.bar.value)
      // Settled once more: news of the first settling is not news of this one.
      val again = settleBar("A", "First", worktreeRemoved = false)
      val second = bars.show(again)
      bars.showLater(removed, first)
      assertEquals(again, bars.bar.value)
      bars.showLater(removed, second)
      assertEquals(removed, bars.bar.value)
    }
    finally {
      scope.cancel()
    }
  }

  @Test
  fun `a bar is taken away after its time, and never by the timer of an earlier one`() = kotlinx.coroutines.runBlocking {
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
    try {
      val bars = SettleBars(scope, 300)
      val bar = settleBar("A", "First", worktreeRemoved = false)
      bars.show(bar)
      kotlinx.coroutines.delay(200)
      bars.show(bar)
      kotlinx.coroutines.delay(200)
      assertEquals(bar, bars.bar.value)
      kotlinx.coroutines.withTimeout(5_000) { while (bars.bar.value != null) kotlinx.coroutines.delay(10) }
      bars.show(bar)
      bars.takeAway("B")
      assertEquals(bar, bars.bar.value)
      bars.takeAway("A")
      assertEquals(null, bars.bar.value)
    }
    finally {
      scope.cancel()
    }
  }

  @Test
  fun `a long title is cut so the undo stays reachable`() {
    val bar = settleBar("A", "x".repeat(200), worktreeRemoved = false)
    assertTrue(bar.text.length < 70, bar.text)
    assertTrue(bar.text.endsWith("…\u201d"), bar.text)
  }

  @Test
  fun `a worktree is only removed for a thread that is still settled and has not been worked in since`() {
    val settled = thread("A", "/x", ThreadState.SETTLED).copy(finishedAt = 5)
    assertTrue(mayRemoveWorktree(settled, settled))
    // Brought back with Undo while the question was open.
    assertEquals(false, mayRemoveWorktree(settled, settled.copy(state = ThreadState.IDLE)))
    // Brought back, used, and settled again: a different settling from the one that was asked about.
    assertEquals(false, mayRemoveWorktree(settled, settled.copy(finishedAt = 9)))
    assertEquals(false, mayRemoveWorktree(settled, settled.copy(turnStartedAt = 7, state = ThreadState.WORKING)))
    assertEquals(false, mayRemoveWorktree(settled, null))
  }

  // --- the one-line summary ---------------------------------------------------------------------------------------------

  @Test
  fun `the summary counts what is working and what is waiting for the user`() {
    val threads = listOf(
      thread("A", "/x", ThreadState.WORKING), thread("B", "/x", ThreadState.WORKING),
      thread("C", "/x", ThreadState.WAITING), thread("D", "/x", ThreadState.IDLE),
    )
    val state = threadsPanelState(threads, now)
    assertEquals("2 working · 1 needs you", state.summary)
    assertEquals("C", state.needsYouId)
    // The same as numbers, for the bottom bar.
    assertEquals(2 to 1, state.workingCount to state.needsYouCount)
    assertEquals(0 to 0, threadsPanelState(listOf(thread("D", "/x", ThreadState.IDLE)), now).let { it.workingCount to it.needsYouCount })
  }

  @Test
  fun `a part with nothing to count is left out, and nothing at all gives no summary`() {
    assertEquals("1 working", threadsPanelState(listOf(thread("A", "/x", ThreadState.WORKING)), now).summary)
    assertEquals("2 need you", threadsPanelState(listOf(thread("A", "/x", ThreadState.WAITING), thread("B", "/x", ThreadState.WAITING).copy(question = true)), now).summary)
    val quiet = threadsPanelState(listOf(thread("A", "/x", ThreadState.IDLE), thread("B", "/x", ThreadState.SETTLED)), now)
    assertEquals("", quiet.summary)
    assertEquals(null, quiet.needsYouId)
  }

  @Test
  fun `a failed turn also needs the user, but only until they have seen it`() {
    val failed = idle { it.copy(outcome = TurnOutcome.FAILED, finishedAt = 5, readAt = 0) }
    assertEquals("1 needs you", threadsPanelState(listOf(failed), now).summary)
    assertEquals("", threadsPanelState(listOf(failed.copy(readAt = 9)), now).summary)
    assertEquals("", threadsPanelState(listOf(failed), now, selectedId = "A").summary)
  }

  private fun limited(until: Long? = now / 1000 + 72 * 60) = idle { it.copy(outcome = TurnOutcome.LIMITED, finishedAt = 5, readAt = 0, limitedUntil = until) }

  @Test
  fun `a thread a limit stopped is limited until the limit resets, seen or not`() {
    assertEquals(ThreadStatus.LIMITED, threadStatus(limited(), nowMs = now))
    assertEquals(ThreadStatus.LIMITED, threadStatus(limited().copy(readAt = 9), selected = true, nowMs = now))
    // The agent did not say when: limited until something else happens in the thread.
    assertEquals(ThreadStatus.LIMITED, threadStatus(limited(until = null), nowMs = now))
    assertEquals(ThreadStatus.IDLE, threadStatus(limited(until = now / 1000), nowMs = now))
    assertEquals(ThreadStatus.IDLE, threadStatus(limited(until = now / 1000 - 60), nowMs = now))
    // A limit on the thread's usage is not the thread's state: only how its own last turn ended is.
    val high = idle { it.copy(outcome = TurnOutcome.DONE, finishedAt = 5, readAt = 9, usage = j3.usage.ThreadUsage(1, 2, limits = listOf(j3.usage.UsageLimit("five_hour", "rejected", 100.0, now / 1000 + 60)))) }
    assertEquals(ThreadStatus.IDLE, threadStatus(high, nowMs = now))
    assertEquals(ThreadStatus.SETTLED, threadStatus(limited().copy(state = ThreadState.SETTLED), nowMs = now))
  }

  @Test
  fun `a limited row says Limited and when the limit resets`() {
    val row = threadsPanelState(listOf(limited()), now).groups.single().rows.single()
    assertEquals(listOf("Limited", "resets in 1h 12m", "Replay"), listOf(row.statusLabel, row.note, row.subtitle))
    assertEquals(false, row.live)
    assertEquals("", threadsPanelState(listOf(limited(until = null)), now).groups.single().rows.single().note)
    val over = threadsPanelState(listOf(limited(until = now / 1000 - 1)), now).groups.single().rows.single()
    assertEquals("" to "", over.statusLabel to over.note)
    assertEquals("", threadsPanelState(listOf(idle()), now).groups.single().rows.single().note)
  }

  @Test
  fun `a limited thread needs the user until they have seen it`() {
    assertEquals("1 needs you" to "A", threadsPanelState(listOf(limited()), now).let { it.summary to it.needsYouId })
    assertEquals("", threadsPanelState(listOf(limited().copy(readAt = 9)), now).summary)
    assertEquals("", threadsPanelState(listOf(limited()), now, selectedId = "A").summary)
    // Once the limit has reset there is nothing left to do about it.
    assertEquals("", threadsPanelState(listOf(limited(until = now / 1000 - 1)), now).summary)
  }

  // --- the window's title bar -------------------------------------------------------------------------------------------

  @Test
  fun `the title bar names the project, the thread and its branch`() {
    val t = thread("A", "/x/postplan", ThreadState.IDLE).copy(title = "Add expiring draft share links", branch = "j3/expiring-share-links")
    assertEquals(ToolbarTitle("postplan", "Add expiring draft share links", "j3/expiring-share-links"), toolbarTitle(t))
    assertEquals(ToolbarTitle("postplan", "Title A", null), toolbarTitle(thread("A", "/x/postplan/", ThreadState.IDLE)))
  }

  @Test
  fun `with no thread in front the title bar only says j3`() {
    assertEquals(ToolbarTitle(null, "j3", null), toolbarTitle(null))
  }

  @Test
  fun `a thread without a project is filed under scratch`() = j3.withTempHome { home ->
    val t = thread("A", home.resolve("scratch/2026-11-26-abc").toString(), ThreadState.IDLE)
    assertEquals("Scratch", toolbarTitle(t).project)
  }

  // --- looking: which row is in front, searching ------------------------------------------------------------------------

  @Test
  fun `the row of the thread in front is marked`() {
    val state = threadsPanelState(listOf(thread("A", "/x/a", ThreadState.IDLE), thread("B", "/x/a", ThreadState.IDLE)), now, selectedId = "B")
    assertEquals(listOf(false, true), state.groups.single().rows.map { it.selected })
  }

  @Test
  fun `searching keeps the rows whose title or project matches, whatever the case, and drops empty groups`() {
    val state = threadsPanelState(listOf(
      thread("A", "/x/alpha", ThreadState.IDLE).copy(title = "Add share links"),
      thread("B", "/x/alpha", ThreadState.IDLE).copy(title = "Fix login"),
      thread("C", "/x/beta", ThreadState.SETTLED).copy(title = "Share page copy"),
    ), now)
    val found = state.search("SHARE")
    assertEquals(listOf("alpha", "Settled"), found.groups.map { it.title })
    assertEquals(listOf("A", "C"), found.groups.flatMap { it.rows }.map { it.threadId })
    assertEquals(listOf("C"), state.search("beta").groups.flatMap { it.rows }.map { it.threadId })
    assertEquals(state, state.search("  "))
    assertTrue(state.search("nothing like this").groups.isEmpty())
  }

  // --- the project switcher ---------------------------------------------------------------------------------------------

  @Test
  fun `the switcher lists all projects first, then each project by name with its thread count, then scratch`() = j3.withTempHome { home ->
    val scratch = home.resolve("scratch/2026-11-26-abc").toString()
    val choices = projectChoices(listOf(
      thread("A", "/x/beta", ThreadState.IDLE), thread("B", "/x/alpha", ThreadState.WORKING),
      thread("C", "/x/alpha/", ThreadState.SETTLED), thread("D", scratch, ThreadState.IDLE),
    ))
    assertEquals(
      listOf(ProjectChoice(null, "All projects", 4), ProjectChoice("/x/alpha", "alpha", 2), ProjectChoice("/x/beta", "beta", 1), ProjectChoice(SCRATCH_PROJECT, "Scratch", 1)),
      choices,
    )
  }

  @Test
  fun `two projects with the same folder name are told apart by their parent folder`() {
    val choices = projectChoices(listOf(thread("A", "/work/api", ThreadState.IDLE), thread("B", "/play/api", ThreadState.IDLE)))
    assertEquals(listOf("All projects", "api (play)", "api (work)"), choices.map { it.name })
  }

  @Test
  fun `picking a project keeps only its threads, and all projects keeps everything`() = j3.withTempHome { home ->
    val scratch = home.resolve("scratch/2026-11-26-abc").toString()
    val threads = listOf(thread("A", "/x/beta", ThreadState.IDLE), thread("B", "/x/alpha", ThreadState.IDLE), thread("C", "/x/alpha/", ThreadState.SETTLED), thread("D", scratch, ThreadState.IDLE))
    assertEquals(listOf("B", "C"), inProject(threads, "/x/alpha").map { it.id })
    assertEquals(listOf("D"), inProject(threads, SCRATCH_PROJECT).map { it.id })
    assertEquals(threads, inProject(threads, null))
    // A project whose last thread was deleted shows nothing rather than everything.
    assertTrue(inProject(threads, "/x/gone").isEmpty())
  }

  @Test
  fun `the title beside the switcher is the thread and its branch`() {
    val t = thread("A", "/x/postplan", ThreadState.IDLE).copy(title = "Add share links", branch = "j3/share")
    assertEquals("Add share links   ⎇ j3/share", titleText(toolbarTitle(t)))
    assertEquals("Add share links", titleText(toolbarTitle(t.copy(branch = null))))
    assertEquals("", titleText(toolbarTitle(null)))
  }

  @Test
  fun `a project that was added but has no thread yet is in the switcher, with nothing counted`() {
    val choices = projectChoices(listOf(thread("A", "/x/alpha", ThreadState.IDLE)), registered = listOf("/x/new-one/", "/x/alpha"))
    assertEquals(listOf(ProjectChoice(null, "All projects", 1), ProjectChoice("/x/alpha", "alpha", 1), ProjectChoice("/x/new-one", "new-one", 0)), choices)
  }

  private fun sub(key: String, state: j3.threads.SubagentState, task: String = "Task $key", startedAt: Long? = 1_000, endedAt: Long? = null) =
    j3.threads.SubagentInfo(key, task, null, state, startedAt, endedAt)

  @Test
  fun `subagents that run, wait or failed are rows under their thread, and the subtitle counts them all`() {
    val running = thread("A", "/x/alpha", ThreadState.WORKING).copy(turnStartedAt = 0, subagents = listOf(
      sub("k1", j3.threads.SubagentState.RUNNING), sub("k2", j3.threads.SubagentState.DONE, endedAt = 4_000),
      sub("k3", j3.threads.SubagentState.FAILED, endedAt = 13_000), sub("k4", j3.threads.SubagentState.WAITING, startedAt = null),
    ))
    val state = threadsPanelState(listOf(running, thread("B", "/x/alpha", ThreadState.IDLE)), nowMs = 61_000)
    val row = state.groups[0].rows.single()
    assertEquals(listOf(
      SubagentRow("k1", "Task k1", ThreadStatus.WORKING, "running", "1m 0s"),
      SubagentRow("k3", "Task k3", ThreadStatus.FAILED, "failed", "12s"),
      SubagentRow("k4", "Task k4", ThreadStatus.APPROVAL, "needs you", ""),
    ), row.children)
    assertEquals("4 subagents · alpha · Replay", row.subtitle)
    // The list still counts threads: one working, and two rows in all.
    assertEquals("1 working", state.summary)
    assertEquals(listOf(1, 1), state.groups.map { it.rows.size })
    assertEquals(2, state.threadIds.size)
    assertTrue(state.ticking)
    // Closed with the row's mark, the children are not drawn. The row keeps them.
    assertEquals(emptyList<SubagentRow>(), childrenShown(row, setOf("A")))
    assertEquals(3, childrenShown(row, setOf("B")).size)
  }

  @Test
  fun `a subagent that needs the user makes its thread need the user, and nothing more is counted`() {
    val waiting = thread("A", "/x/alpha", ThreadState.WAITING).copy(subagents = listOf(sub("k1", j3.threads.SubagentState.WAITING), sub("k2", j3.threads.SubagentState.WAITING)))
    val state = threadsPanelState(listOf(waiting))
    assertEquals(ThreadStatus.APPROVAL, state.groups.single().rows.single().status)
    assertEquals("1 needs you", state.summary)
    assertEquals("A", state.needsYouId)
  }

  @Test
  fun `after the turn the row says how many subagents ran, and a thread that had none says nothing`() {
    val done = thread("A", "/x/alpha", ThreadState.IDLE).copy(subagentsRan = 3)
    val row = threadsPanelState(listOf(done, thread("B", "/x/alpha", ThreadState.IDLE).copy(subagentsRan = 1), thread("C", "/x/alpha", ThreadState.IDLE))).groups.single().rows
    assertEquals(listOf("3 subagents ran · Replay", "1 subagent ran · Replay", "Replay"), row.map { it.subtitle })
    assertTrue(row.all { it.children.isEmpty() })
    // One that failed stays under the thread after the turn; a settled thread shows none.
    val failed = thread("D", "/x/alpha", ThreadState.IDLE).copy(subagents = listOf(sub("k1", j3.threads.SubagentState.FAILED, endedAt = 2_000), sub("k2", j3.threads.SubagentState.DONE, endedAt = 2_000)))
    assertEquals(listOf("k1"), threadsPanelState(listOf(failed)).groups.single().rows.single().children.map { it.key })
    assertEquals("2 subagents · Replay", threadsPanelState(listOf(failed)).groups.single().rows.single().subtitle)
    assertEquals(emptyList<SubagentRow>(), threadsPanelState(listOf(failed.copy(state = ThreadState.SETTLED))).groups.single().rows.single().children)
  }

  @Test
  fun `a subagent's task is one line of plain text`() {
    val thread = thread("A", "/x/alpha", ThreadState.WORKING).copy(subagents = listOf(sub("k1", j3.threads.SubagentState.RUNNING, task = "Fix\nthe \u202Ebuild " + "x".repeat(500))))
    val task = threadsPanelState(listOf(thread)).groups.single().rows.single().children.single().task
    assertTrue(task.startsWith("Fix⏎the build xxx") && task.length <= 121, task)
  }

  @Test
  fun `searching keeps the subagents of the rows it finds`() {
    val thread = thread("A", "/x/alpha", ThreadState.WORKING).copy(subagents = listOf(sub("k1", j3.threads.SubagentState.RUNNING)))
    assertEquals(1, threadsPanelState(listOf(thread)).search("title a").groups.single().rows.single().children.size)
  }

  @Test
  fun `subagents left running or waiting by a turn that is over are not shown as if they still were`() {
    // As j3 leaves a thread when it was closed in the middle of a turn.
    val left = thread("A", "/x/alpha", ThreadState.IDLE).copy(outcome = TurnOutcome.FAILED, problem = "j3 was closed.", subagents = listOf(
      sub("k1", j3.threads.SubagentState.WAITING), sub("k2", j3.threads.SubagentState.RUNNING), sub("k3", j3.threads.SubagentState.DONE),
    ))
    val state = threadsPanelState(listOf(left), nowMs = 61_000)
    val row = state.groups.single().rows.single()
    assertEquals(emptyList<SubagentRow>(), row.children)
    assertEquals("j3 was closed.", row.subtitle)
    assertTrue(!state.ticking)
  }
}
