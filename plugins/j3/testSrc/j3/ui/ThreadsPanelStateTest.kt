package j3.ui

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TurnOutcome
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ThreadsPanelStateTest {
  @Test
  fun `the question before a deletion does not name j3's own folder`() {
    val own = deleteQuestion("T", "/Users/u/.j3/workspace", null, null, clean = false, scratch = true, ownFolder = true)
    assertEquals("Delete the thread \"T\" and its transcript? Files in its folder are not touched.", own)
    assertTrue("/Users/u/.j3" !in own, own)
    assertEquals("Delete the thread \"T\" and its transcript? Its scratch folder /s/1 stays on disk.", deleteQuestion("T", "/s/1", null, null, clean = false, scratch = true, ownFolder = false))
    assertEquals("Delete the thread \"T\" and its transcript? Files in the project are not touched.", deleteQuestion("T", "/work/alpha", null, null, clean = false, scratch = false, ownFolder = false))
    assertEquals("Delete the thread \"T\" and its transcript? Its worktree /w/1 and branch j3/x stay as they are.", deleteQuestion("T", "/work/alpha", "/w/1", "j3/x", clean = false, scratch = false, ownFolder = false))
  }

  @Test
  fun `settle through the store settles an idle thread and leaves one that works since the click`() = j3.withTempHome {
    val store = j3.threads.ThreadStore()
    val idle = store.create("/tmp", "replay", null, "Idle").id
    val working = store.create("/tmp", "replay", null, "Working").id
    store.update(working) { it.copy(state = ThreadState.WORKING) }
    assertEquals(ThreadState.SETTLED, settleInStore(store, idle, settle = true)?.state)
    assertEquals(null, settleInStore(store, working, settle = true))
    assertEquals(ThreadState.WORKING, store.get(working)?.state)
    // Brought back: only the settled one.
    assertEquals(ThreadState.IDLE, settleInStore(store, idle, settle = false)?.state)
    assertEquals(null, settleInStore(store, working, settle = false))
    // A thread deleted meanwhile is not settled, and nothing is thrown.
    assertEquals(null, settleInStore(store, "gone", settle = true))
  }

  @Test
  fun `only an idle thread is settled, and only a settled one is brought back`() {
    assertEquals(ThreadState.SETTLED, stateAfterSettle(ThreadState.IDLE, settle = true))
    // The thread got a message between the click and the write: it works on.
    assertEquals(null, stateAfterSettle(ThreadState.WORKING, settle = true))
    assertEquals(null, stateAfterSettle(ThreadState.WAITING, settle = true))
    assertEquals(null, stateAfterSettle(ThreadState.SETTLED, settle = true))
    assertEquals(ThreadState.IDLE, stateAfterSettle(ThreadState.SETTLED, settle = false))
    assertEquals(null, stateAfterSettle(ThreadState.WORKING, settle = false))
  }

  private fun thread(id: String, project: String, state: ThreadState, updatedAt: Long = 0) =
    // With a session of the agent: a thread that has had a message. One without is a draft.
    J3Thread(id, "Title $id", project, "replay", null, state, "session-$id", 0, updatedAt)

  // --- the inbox: sections ---------------------------------------------------------------------------------------------

  private val now = 1_800_000_000_000L
  private fun idle(change: (J3Thread) -> J3Thread = { it }) = change(thread("A", "/x/alpha", ThreadState.IDLE))
  private fun failed(id: String = "A") = thread(id, "/x/alpha", ThreadState.IDLE).copy(outcome = TurnOutcome.FAILED, finishedAt = now - 60_000, problem = "Agent process exited (code 1)")
  private fun limited(until: Long? = now / 1000 + 72 * 60) = idle { it.copy(outcome = TurnOutcome.LIMITED, finishedAt = 5, readAt = 0, limitedUntil = until) }

  @Test
  fun `a section head says its title, and a closed one adds the count`() {
    assertEquals("Working", sectionHeadText("Working", 1, false))
    assertEquals("Settled 12", sectionHeadText("Settled", 12, true))
  }

  @Test
  fun `the list is an inbox - pinned, needs you, working, done, settled - and an empty section is left out`() {
    val state = threadsPanelState(listOf(
      thread("A", "/x/alpha", ThreadState.WORKING),
      thread("B", "/x/alpha", ThreadState.IDLE),
      thread("C", "/x/beta", ThreadState.IDLE),
      thread("D", "/x/beta", ThreadState.SETTLED),
      thread("E", "/x/beta", ThreadState.WAITING),
      thread("P", "/x/beta", ThreadState.IDLE).copy(pinned = true),
    ), now)
    assertEquals(listOf("Pinned", "Needs you", "Working", "Done", "Settled"), state.groups.map { it.title })
    assertEquals(listOf(PINNED_ID, NEEDS_YOU_ID, WORKING_ID, DONE_ID, SETTLED_ID), state.groups.map { it.id })
    assertEquals(listOf("pinned", "needs-you", "working", "done", "settled"), state.groups.map { it.id })
    assertEquals(listOf(listOf("P"), listOf("E"), listOf("A"), listOf("B", "C"), listOf("D")), state.groups.map { group -> group.rows.map { it.threadId } })
    assertEquals(listOf(RowKind.DONE, RowKind.NEEDS_YOU, RowKind.WORKING, RowKind.DONE, RowKind.SETTLED), state.groups.map { it.rows.first().kind })
    // A project is not a section by default: the done threads of every project are together.
    assertEquals(listOf("Working", "Settled"), threadsPanelState(listOf(thread("A", "/x/alpha", ThreadState.WORKING), thread("D", "/x/beta", ThreadState.SETTLED)), now).groups.map { it.title })
    assertEquals(setOf(SETTLED_ID), INITIALLY_COLLAPSED)
  }

  // --- a thread whose background subagent runs (part 34) -----------------------------------------------------------------

  /** An idle thread whose last turn ended well after the last look of the user, with [agents] background subagents that run. */
  private fun behind(agents: Int = 1, id: String = "A") = thread(id, "/x/alpha", ThreadState.IDLE).copy(outcome = TurnOutcome.DONE, finishedAt = now - 60_000, readAt = 1, live = j3.threads.LiveCounts(subagents = agents))

  @Test
  fun `an idle thread with a running background subagent is shown as working, and is not done or unread`() {
    val thread = behind()
    assertEquals(ThreadStatus.WORKING, threadStatus(thread, nowMs = now))
    assertTrue(worksBehind(thread, threadStatus(thread, nowMs = now)))
    val state = threadsPanelState(listOf(thread), now)
    assertEquals(listOf("Working"), state.groups.map { it.title })
    val row = state.groups.single().rows.single()
    assertEquals(RowKind.WORKING, row.kind)
    assertEquals(StateWord("Working", RowTone.Success, j3.ui.kit.DotState.Working), stateWord(row))
    // The turn ended after the last look. The thread is not unread while the subagent runs.
    assertEquals(false, row.unread)
    assertEquals("", row.time)
    // The user marked it unread: the store wrote a last look at the time 0. That mark stays.
    assertEquals(true, threadsPanelState(listOf(thread.copy(readAt = 0)), now).groups.single().rows.single().unread)
    assertEquals("1 working", state.summary)
    assertEquals(1, state.workingCount)
  }

  @Test
  fun `a thread with a background command only is done, and a thread whose last subagent ended is done and unread`() {
    val command = behind(agents = 0)
    val state = threadsPanelState(listOf(command), now)
    assertEquals(listOf("Done"), state.groups.map { it.title })
    assertEquals(ThreadStatus.DONE_UNREAD, threadStatus(command, nowMs = now))
    assertEquals(false, worksBehind(command, threadStatus(command, nowMs = now)))
    // After the end: no count, and a new time of the end.
    val ended = behind(agents = 0).copy(finishedAt = now - 1_000, readAt = now - 30_000)
    val after = threadsPanelState(listOf(ended), now)
    assertEquals(listOf("Done"), after.groups.map { it.title })
    assertEquals(true, after.groups.single().rows.single().unread)
    assertEquals("", after.summary)
  }

  @Test
  fun `a failure and a limit win over running background work`() {
    // Ruling 18 (the user, 2026-12-21): a failed or limited reply is under Needs you at once; Failed outranks Working.
    val failed = failed().copy(live = j3.threads.LiveCounts(commands = 1))
    assertEquals(ThreadStatus.FAILED, threadStatus(failed, nowMs = now))
    assertEquals(listOf("Needs you"), threadsPanelState(listOf(failed), now).groups.map { it.title })
    val limited = limited().copy(live = j3.threads.LiveCounts(subagents = 1))
    assertEquals(ThreadStatus.LIMITED, threadStatus(limited, nowMs = now))
    assertEquals(listOf("Needs you"), threadsPanelState(listOf(limited), now).groups.map { it.title })
    val before = thread("A", "/x/alpha", ThreadState.WORKING)
    assertEquals(listOf(j3.attention.AttentionKind.FAILED), j3.attention.attentionEvents(before, failed.copy(finishedAt = now)).map { it.kind })
  }

  @Test
  fun `a failed reply's row shows Failed and its live work together, and never Done while work lives`() {
    val failed = failed().copy(live = j3.threads.LiveCounts(commands = 1, subagents = 1))
    val row = rowOf(threadsPanelState(listOf(failed), now), "A")
    assertEquals(ThreadStatus.FAILED, row.status)
    assertEquals(2, row.liveWork)
    // The work ends: Failed stays, with no live work.
    assertEquals(0, rowOf(threadsPanelState(listOf(failed.copy(live = j3.threads.LiveCounts())), now), "A").liveWork)
    // A done reply with live work is Working, never Done.
    val done = behind(0).copy(live = j3.threads.LiveCounts(commands = 1))
    assertEquals(ThreadStatus.WORKING, threadStatus(done, nowMs = now))
    assertEquals(1, rowOf(threadsPanelState(listOf(done), now), "A").liveWork)
  }

  // --- the row after the reply, while its work lives (#79 L1) -------------------------------------------------------------

  /** Release 0.1.7: the reply started 22 minutes ago and ended; a command and a subagent of it still run. */
  private fun released() = behind(agents = 1).copy(title = "Release 0.1.7", lastSaid = "Released 0.1.7 to the beta channel.",
    live = j3.threads.LiveCounts(commands = 1, subagents = 1, since = now - 22 * 60_000))

  @Test
  fun `after the reply with live work the row says Reply done · Background · 2 and stays under Working`() {
    val state = threadsPanelState(listOf(released()), now)
    assertEquals(listOf("Working"), state.groups.map { it.title })
    val line = line2(rowOf(state, "A"))!!
    assertEquals("Reply done · Background · 2", line.text)
    assertEquals(2, line.background)
    assertTrue(line.replyDone)
  }

  @Test
  fun `its time counts from the reply's turn start`() {
    assertEquals("22m", rowOf(threadsPanelState(listOf(released()), now), "A").time)
  }

  @Test
  fun `it says Release 0-1-7, Working, 22 minutes, reply done, 2 in the background`() {
    val said = rowSaid(rowOf(threadsPanelState(listOf(released()), now), "A"))
    assertTrue(said.startsWith("Release 0.1.7, Working, 22 minutes, reply done, 2 in the background, "), said)
    assertFalse("22m" in said, said)
  }

  @Test
  fun `a live subagent of Claude keeps its child row after the reply`() {
    val kid = sub("bg-t3-agent", j3.threads.SubagentState.RUNNING, task = "Check the changelog against the tags", startedAt = now - 6 * 60_000)
    val rows = rowOf(threadsPanelState(listOf(released().copy(agentId = "claude", subagents = listOf(kid))), now), "A").children
    assertEquals(listOf(SubagentRow("bg-t3-agent", "Check the changelog against the tags", ThreadStatus.WORKING, "Working", "6m")), rows)
    // A launch row the turn left behind, of an agent that is not Codex, still goes.
    assertTrue(rowOf(threadsPanelState(listOf(released().copy(agentId = "claude", subagents = listOf(sub("t3-agent", j3.threads.SubagentState.RUNNING)))), now), "A").children.isEmpty())
  }

  @Test
  fun `when the last entry ends the row is Done with the reply's last words`() {
    val ended = released().copy(live = j3.threads.LiveCounts())
    val state = threadsPanelState(listOf(ended), now)
    assertEquals(listOf("Done"), state.groups.map { it.title })
    assertEquals("Released 0.1.7 to the beta channel.", line2(rowOf(state, "A"))?.text)
  }

  @Test
  fun `a failed reply's row says its problem and Background · N`() {
    val failed = failed().copy(live = j3.threads.LiveCounts(commands = 1, subagents = 1))
    val line = line2(rowOf(threadsPanelState(listOf(failed), now), "A"))!!
    assertEquals(2, line.background)
    assertFalse(line.replyDone)
    assertEquals(RowTone.Danger, line.tone)
  }

  @Test
  fun `during the turn a live child row stands only while its launch row runs, and is counted once`() {
    val launch = sub("t3-agent", j3.threads.SubagentState.RUNNING)
    val child = sub("bg-t3-agent", j3.threads.SubagentState.RUNNING)
    val turn = thread("A", "/x/alpha", ThreadState.WORKING).copy(agentId = "claude", turnStartedAt = now - 60_000, live = j3.threads.LiveCounts(subagents = 1))
    val both = rowOf(threadsPanelState(listOf(turn.copy(subagents = listOf(launch, child))), now), "A")
    assertEquals(listOf("t3-agent"), both.children.map { it.key })
    assertEquals("1 subagent", both.subagentsWords)
    // The launch row ended (the subagent went to the background): its child row stands.
    val launched = rowOf(threadsPanelState(listOf(turn.copy(subagents = listOf(launch.copy(state = j3.threads.SubagentState.DONE), child))), now), "A")
    assertEquals(listOf("bg-t3-agent"), launched.children.map { it.key })
    assertEquals("1 subagent", launched.subagentsWords)
  }

  @Test
  fun `a limited reply's row also says Background · N`() {
    val limited = limited().copy(live = j3.threads.LiveCounts(commands = 2))
    assertEquals(2, line2(rowOf(threadsPanelState(listOf(limited), now), "A"))!!.background)
  }

  @Test
  fun `a thread with a live command and no subagent is Working`() {
    assertEquals(ThreadStatus.WORKING, threadStatus(behind(0).copy(live = j3.threads.LiveCounts(commands = 1)), nowMs = now))
  }

  @Test
  fun `a pinned thread with a running background subagent stays in Pinned and keeps its Working state`() {
    val state = threadsPanelState(listOf(behind().copy(pinned = true), thread("B", "/x/alpha", ThreadState.IDLE)), now)
    assertEquals(listOf("Pinned" to listOf("A"), "Done" to listOf("B")), state.groups.map { group -> group.title to group.rows.map { it.threadId } })
    val row = rowOf(state, "A")
    assertEquals(RowKind.WORKING, row.kind)
    assertEquals(ThreadStatus.WORKING, row.status)
    assertEquals(StateWord("Working", RowTone.Success, j3.ui.kit.DotState.Working), stateWord(row))
    assertFalse(row.pinMark)
    assertEquals(1, state.workingCount)
    assertEquals("1 working", state.summary)
  }

  @Test
  fun `a wait and a settled thread win over a running background subagent`() {
    val waiting = thread("A", "/x/alpha", ThreadState.WAITING).copy(live = j3.threads.LiveCounts(subagents = 1))
    assertEquals(ThreadStatus.APPROVAL, threadStatus(waiting, nowMs = now))
    assertEquals(listOf("Needs you"), threadsPanelState(listOf(waiting), now).groups.map { it.title })
    val settled = thread("A", "/x/alpha", ThreadState.SETTLED).copy(live = j3.threads.LiveCounts(subagents = 1))
    assertEquals(ThreadStatus.SETTLED, threadStatus(settled, nowMs = now))
    assertEquals(listOf("Settled"), threadsPanelState(listOf(settled), now).groups.map { it.title })
    // A turn that the user stopped, and a thread with no outcome, are shown as working.
    assertEquals(ThreadStatus.WORKING, threadStatus(behind().copy(outcome = TurnOutcome.STOPPED), nowMs = now))
    assertEquals(ThreadStatus.WORKING, threadStatus(behind().copy(outcome = null), nowMs = now))
    // The thread in front is shown as working too.
    assertEquals(ThreadStatus.WORKING, threadStatus(behind(), selected = true, nowMs = now))
  }

  @Test
  fun `with the list by project, a thread with a running background subagent is in Working, not in the section of its project`() {
    val state = threadsPanelState(listOf(behind(), thread("B", "/x/alpha", ThreadState.IDLE), thread("W", "/x/beta", ThreadState.WORKING)), now, byProject = true)
    assertEquals(listOf("Working" to listOf("A", "W"), "alpha" to listOf("B")), state.groups.map { group -> group.title to group.rows.map { it.threadId } })
    assertEquals("2 working", state.summary)
  }

  @Test
  fun `a thread whose branch has a pull request carries its chip`() {
    val merged = thread("A", "/x/alpha", ThreadState.SETTLED).copy(branch = "j3/a", pull = j3.pulls.PullRef(41, j3.pulls.PullState.MERGED, false, "https://github.com/o/n/pull/41", 1))
    val open = thread("B", "/x/alpha", ThreadState.SETTLED).copy(branch = "j3/b", pull = j3.pulls.PullRef(44, j3.pulls.PullState.OPEN, false, "https://github.com/o/n/pull/44", 1))
    val none = thread("C", "/x/alpha", ThreadState.SETTLED).copy(branch = "j3/c")
    val rows = threadsPanelState(listOf(merged, open, none), now).groups.flatMap { it.rows }.associateBy { it.threadId }
    assertEquals("#41 merged" to j3.pulls.PullTone.MERGED, rows.getValue("A").pull to rows.getValue("A").pullTone)
    assertEquals("#44 open" to j3.pulls.PullTone.OPEN, rows.getValue("B").pull to rows.getValue("B").pullTone)
    assertEquals(null, rows.getValue("C").pull)
    // gh was asked for C's branch and named none: `no PR`, dim.
    val asked = threadsPanelState(listOf(none.copy(pullAsked = true)), now).groups.flatMap { it.rows }.single()
    assertEquals("no PR" to null, asked.pull to asked.pullTone)
  }

  @Test
  fun `an archived thread is in no section, and the link under Settled counts what is archived`() {
    val archived = thread("Z", "/x/alpha", ThreadState.SETTLED).copy(archivedAt = 5)
    val state = threadsPanelState(listOf(thread("D", "/x/beta", ThreadState.SETTLED), archived), now, archived = 14)
    assertEquals(listOf(listOf("D")), state.groups.map { group -> group.rows.map { it.threadId } })
    assertEquals("Archived · 14", state.archivedLink)
    assertEquals(null, threadsPanelState(listOf(thread("D", "/x/beta", ThreadState.SETTLED)), now).archivedLink)
    // Only archived threads: no section, and the link still leads to them.
    val only = threadsPanelState(listOf(archived), now, archived = 1)
    assertEquals(emptyList<ThreadGroup>(), only.groups)
    assertEquals("Archived · 1", only.archivedLink)
    // Searching the list finds no archived thread.
    assertEquals(emptyList<ThreadGroup>(), only.search("Title Z").groups)
  }

  @Test
  fun `Codex on 921dc87710 - Back wins over a list still being read, and the list is read off the caller's thread`() = kotlinx.coroutines.runBlocking {
    val shown = ArchivedShown()
    val changes = kotlinx.coroutines.flow.MutableStateFlow<Any?>(0L)
    val reading = kotlinx.coroutines.CompletableDeferred<Unit>()
    val release = kotlinx.coroutines.CompletableDeferred<Unit>()
    val readOn = java.util.concurrent.atomic.AtomicReference<String>()
    val job = launch(kotlinx.coroutines.Dispatchers.Default) {
      archivedFeed(shown.asks, changes, kotlinx.coroutines.Dispatchers.IO) { all ->
        readOn.set(Thread.currentThread().name)
        if (!reading.isCompleted) { reading.complete(Unit); kotlinx.coroutines.runBlocking { release.await() } }
        ArchivedList("Archived · 1", emptyList(), false, all, null)
      }.collect { (ask, list) -> shown.publish(ask, list) }
    }
    shown.ask(true)
    kotlinx.coroutines.withTimeout(5_000) { reading.await() }
    // Back, while that list is read: the read that ends after it is not shown.
    shown.ask(null)
    release.complete(Unit)
    kotlinx.coroutines.delay(300)
    assertEquals(null, shown.shown.value)
    shown.ask(false)
    kotlinx.coroutines.withTimeout(5_000) { while (shown.shown.value?.all != false) kotlinx.coroutines.delay(10) }
    assertTrue(readOn.get().contains("DefaultDispatcher"), readOn.get())
    job.cancel()
  }

  @Test
  fun `Codex on 0234ea7769 - a list read for an earlier ask is never shown, however late it comes`() {
    val shown = ArchivedShown()
    val list = ArchivedList("Archived · 1", emptyList(), false, true, null)
    shown.ask(true)
    val first = shown.asks.value!!
    // It was read; Back comes before it is put up.
    shown.ask(null)
    assertEquals(false, shown.publish(first, list))
    assertEquals(null, shown.shown.value)
    shown.ask(false)
    assertEquals(false, shown.publish(first, list), "an older ask of the same kind")
    assertEquals(true, shown.publish(shown.asks.value!!, list))
    assertEquals(list, shown.shown.value)
    shown.ask(null)
    assertEquals(null, shown.shown.value)
  }

  @Test
  fun `Codex on 0234ea7769 - the list is read again when what it shows changes, not with every streamed word`() = kotlinx.coroutines.runBlocking {
    val revisions = kotlinx.coroutines.flow.flow { for (i in 0 until 100) emit(i.toLong()) }
    var facts = "a"
    val seen = archivedChanges(revisions) { facts.also { if (it == "a") facts = "a" } }.toList(ArrayList<Any?>())
    assertEquals(1, seen.size)
    var n = 0
    val changing = archivedChanges(revisions) { if (n++ < 50) "a" else "b" }.toList(ArrayList<Any?>())
    assertEquals(listOf<Any?>("a", "b"), changing)
  }

  @Test
  fun `Codex on 3a60df175c - the list is read again for a deletion, the hour and the thread in front`() {
    val a = thread("a", "/x/alpha", ThreadState.SETTLED).copy(archivedAt = 5)
    val b = thread("b", "/x/beta", ThreadState.IDLE)
    val hour = 3_600_000L
    val base = archivedFacts(listOf(a, b), { false }, null, "b", now)
    assertEquals(base, archivedFacts(listOf(a, b), { false }, null, "b", now + 60_000 - now % 60_000), "a minute later, within the hour")
    assertTrue(base != archivedFacts(listOf(a, b), { it == "a" }, null, "b", now), "a deletion begun")
    assertTrue(base != archivedFacts(listOf(a, b), { false }, null, "b", now + hour), "the ages may say something else")
    // The thread in front that is being deleted is no thread in front.
    assertEquals(archivedFacts(listOf(a, b), { it == "b" }, null, null, now), archivedFacts(listOf(a, b), { it == "b" }, null, "b", now))
    // A thread that is not archived and not in front changes nothing.
    assertEquals(base, archivedFacts(listOf(a, b.copy(title = "streaming")), { false }, null, "b", now))
  }

  @Test
  fun `Codex on 3a60df175c - a fault in reading the facts or the list stops nothing after it`() = kotlinx.coroutines.runBlocking {
    var n = 0
    val facts = archivedChanges(kotlinx.coroutines.flow.flowOf(1, 2, 3)) { if (++n == 2) throw SecurityException("no") else n }.toList(ArrayList<Any?>())
    assertEquals(listOf<Any?>(1, 3), facts)
    val shown = ArchivedShown()
    val changes = kotlinx.coroutines.flow.MutableStateFlow<Any?>(0)
    var reads = 0
    val job = launch(kotlinx.coroutines.Dispatchers.Default) {
      archivedFeed(shown.asks, changes, kotlinx.coroutines.Dispatchers.IO) { all ->
        if (++reads == 1) throw java.io.UncheckedIOException(java.io.IOException("disk"))
        ArchivedList("Archived · 1", emptyList(), false, all, null)
      }.collect { (ask, list) -> shown.publish(ask, list) }
    }
    shown.ask(true)
    kotlinx.coroutines.delay(300)
    assertEquals(null, shown.shown.value)
    changes.value = 1
    kotlinx.coroutines.withTimeout(5_000) { while (shown.shown.value == null) kotlinx.coroutines.delay(10) }
    job.cancel()
  }

  @Test
  fun `the archived list keeps the board's one line only where it fits`() {
    // Narrower than the bound the choice and the buttons go under the words.
    assertTrue(archivedOnOneLine(400))
    // ThreadListA.png A2: one line at 316, under the words at 240; the bound grows with the font.
    assertTrue(archivedOnOneLine(316))
    assertTrue(archivedOnOneLine(300))
    assertEquals(false, archivedOnOneLine(299))
    assertEquals(false, archivedOnOneLine(240))
    assertEquals(false, archivedOnOneLine(316, base = 15))
    assertTrue(archivedOnOneLine(400, base = 15))
  }

  @Test
  fun `how long ago a thread was archived, in the board's words`() {
    val day = 86_400_000L
    val utc = java.time.ZoneOffset.UTC
    assertEquals("today", archivedAgo(now - 1_000, now, utc))
    assertEquals("today", archivedAgo(now - day + 1, now, utc))
    assertEquals("1d ago", archivedAgo(now - day, now, utc))
    assertEquals("3d ago", archivedAgo(now - 3 * day, now, utc))
    assertEquals("13d ago", archivedAgo(now - 13 * day, now, utc))
    assertEquals("2w ago", archivedAgo(now - 14 * day, now, utc))
    assertEquals("8w ago", archivedAgo(now - 59 * day, now, utc))
    // Two months and more: the day, as the palette says it.
    assertEquals(j3.palette.ago(now - 60 * day, now, utc), archivedAgo(now - 60 * day, now, utc))
    // A clock that went back: today.
    assertEquals("today", archivedAgo(now + 5_000, now, utc))
  }

  @Test
  fun `the archived list - newest first, this project or all, its title and its empty words`() {
    fun archived(id: String, project: String, at: Long) = thread(id, project, ThreadState.SETTLED).copy(archivedAt = at)
    val threads = listOf(archived("a", "/x/alpha", now - 1_000), archived("b", "/x/beta/", now - 3_000), archived("c", "/x/alpha/", now - 2_000), thread("d", "/x/alpha", ThreadState.SETTLED))
    val all = archivedList(threads, thisProject = "/x/alpha", all = true, now = now)
    assertEquals(listOf("a", "c", "b"), all.rows.map { it.id })
    assertEquals("Archived · 3", all.title)
    assertEquals(listOf("alpha", "alpha", "beta"), all.rows.map { it.project })
    assertEquals(listOf("today", "today", "today"), all.rows.map { it.ago })
    assertTrue(all.scopes)
    assertEquals(null, all.empty)
    val mine = archivedList(threads, thisProject = "/x/alpha", all = false, now = now)
    assertEquals(listOf("a", "c"), mine.rows.map { it.id })
    assertEquals("Archived · 2", mine.title)
    // No project in front: all of them, and no choice to make.
    val none = archivedList(threads, thisProject = null, all = false, now = now)
    assertEquals(3, none.rows.size)
    assertEquals(false, none.scopes)
    val empty = archivedList(listOf(thread("d", "/x/alpha", ThreadState.SETTLED)), thisProject = "/x/alpha", all = true, now = now)
    assertEquals("Archived", empty.title)
    assertEquals("Nothing is archived.", empty.empty)
    assertEquals(false, empty.scopes)
    val otherOnly = archivedList(listOf(archived("b", "/x/beta", now)), thisProject = "/x/alpha", all = false, now = now)
    assertEquals("Archived", otherOnly.title)
    assertEquals("Nothing of this project is archived.", otherOnly.empty)
    assertTrue(otherOnly.scopes)
  }

  @Test
  fun `a thread that waits for an approval and one that waits for a question need the user, and are not also working`() {
    val threads = listOf(
      thread("A", "/x/alpha", ThreadState.WAITING).copy(turnStartedAt = now - 13 * 60_000),
      thread("Q", "/x/alpha", ThreadState.WAITING).copy(question = true),
      thread("W", "/x/alpha", ThreadState.WORKING),
    )
    val waiting = mapOf("A" to Waiting("Approval", "gradlew test"), "Q" to Waiting("Question", "Which port should the server use?"))
    val state = threadsPanelState(threads, now, waiting = waiting)
    assertEquals(listOf(NEEDS_YOU_ID, WORKING_ID), state.groups.map { it.id })
    assertEquals(listOf("A", "Q"), state.groups[0].rows.map { it.threadId })
    assertEquals(listOf("W"), state.groups[1].rows.map { it.threadId })
    assertEquals(listOf("Approval", "Question"), state.groups[0].rows.map { it.chip })
    // The second line: the project, then what the thread waits for. At its right, how long the turn has run.
    assertEquals(listOf("gradlew test", "Which port should the server use?"), state.groups[0].rows.map { it.subtitle })
    assertEquals(listOf("13m", ""), state.groups[0].rows.map { it.time })
    // The bottom bar counts what the sections hold.
    assertEquals(2 to 1, state.needsYouCount to state.workingCount)
    assertEquals(listOf(state.needsYouCount, state.workingCount), state.groups.map { it.rows.size })
    assertEquals("A", state.needsYouId)
    // What a thread waits for is not known yet: the row says who works there.
    assertEquals("", threadsPanelState(threads, now).groups[0].rows.first().subtitle)
    assertEquals("Approval", threadsPanelState(threads, now).groups[0].rows.first().chip)
  }

  @Test
  fun `a plan to review is marked Plan`() {
    val row = threadsPanelState(listOf(thread("A", "/x/alpha", ThreadState.WAITING)), now, waiting = mapOf("A" to Waiting("Plan", "plan ready for review"))).groups.single().rows.single()
    assertEquals(listOf("Plan", "plan ready for review"), listOf(row.chip, row.subtitle))
    // The mark is of a thread that waits: what was known of an earlier wait is not shown for a thread that works.
    val works = threadsPanelState(listOf(thread("A", "/x/alpha", ThreadState.WORKING)), now, waiting = mapOf("A" to Waiting("Plan", "plan ready for review"))).groups.single().rows.single()
    assertEquals("" to "", works.chip to works.subtitle)
  }

  @Test
  fun `a thread that failed or met a limit needs the user and is not done, looked at or not`() {
    val state = threadsPanelState(listOf(failed("F"), limited().copy(id = "L"), thread("B", "/x/alpha", ThreadState.IDLE)), now)
    assertEquals(listOf(NEEDS_YOU_ID, DONE_ID), state.groups.map { it.id })
    assertEquals(listOf("F" to "Failed", "L" to "Limited"), state.groups[0].rows.map { it.threadId to it.chip })
    // The second line says the problem, and when the limit resets. At the right, how long ago the turn ended.
    assertEquals(listOf("Agent process exited (code 1)", "resets in 1h 12m"), state.groups[0].rows.map { it.subtitle })
    assertEquals("1m", state.groups[0].rows.first().time)
    assertEquals(listOf("B"), state.groups[1].rows.map { it.threadId })
    assertEquals(2, state.needsYouCount)
    // Looked at, and in front: still what the thread needs.
    val seen = threadsPanelState(listOf(failed("F").copy(readAt = now)), now, selectedId = "F")
    assertEquals(listOf(NEEDS_YOU_ID), seen.groups.map { it.id })
    assertEquals(1 to "F", seen.needsYouCount to seen.needsYouId)
    assertEquals("1 needs you", seen.summary)
    // A failure with nothing said about it, and a limit with no time: the row says who worked there.
    assertEquals("j3/x", threadsPanelState(listOf(failed().copy(problem = null, branch = "j3/x")), now).groups.single().rows.single().subtitle)
    assertEquals("", threadsPanelState(listOf(limited(until = null)), now).groups.single().rows.single().subtitle)
    // Once the limit has reset the thread is done. A settled thread that failed is settled.
    assertEquals(listOf(DONE_ID), threadsPanelState(listOf(limited(until = now / 1000 - 1)), now).groups.map { it.id })
    assertEquals(listOf(SETTLED_ID), threadsPanelState(listOf(failed().copy(state = ThreadState.SETTLED)), now).groups.map { it.id })
  }

  @Test
  fun `an unread finished thread and a read one are both done and not settled, and the unread one keeps its mark`() {
    val unread = thread("U", "/x/alpha", ThreadState.IDLE).copy(outcome = TurnOutcome.DONE, finishedAt = now - 60_000, readAt = 0)
    val read = thread("R", "/x/alpha", ThreadState.IDLE).copy(outcome = TurnOutcome.DONE, finishedAt = now - 7 * 60_000, readAt = now)
    val state = threadsPanelState(listOf(unread, read), now)
    assertEquals(listOf(DONE_ID), state.groups.map { it.id })
    assertEquals(listOf("U" to ThreadStatus.DONE_UNREAD, "R" to ThreadStatus.IDLE), state.groups.single().rows.map { it.threadId to it.status })
    assertEquals(listOf("Done", ""), state.groups.single().rows.map { it.statusLabel })
    // At the right of the title, how long ago the turn ended. Nothing of it needs the user.
    assertEquals(listOf("1m", "7m"), state.groups.single().rows.map { it.time })
    assertEquals(0, state.needsYouCount)
  }

  @Test
  fun `a working row says how long, and its second line the project, the branch of its worktree and the agent`() {
    fun row(t: J3Thread) = threadsPanelState(listOf(t), now).groups.single().rows.single()
    val own = row(thread("A", "/x/alpha", ThreadState.WORKING).copy(turnStartedAt = now - 48_000))
    assertEquals(listOf("48s", ""), listOf(own.time, own.subtitle))
    // No seconds past a minute.
    val tree = row(thread("A", "/x/alpha", ThreadState.WORKING).copy(turnStartedAt = now - 6 * 60_000 - 31_000, branch = "wt/cleanup"))
    assertEquals(listOf("6m", "wt/cleanup"), listOf(tree.time, tree.subtitle))
    assertEquals(listOf("0s", "59s", "1m", "59m", "1h 0m", "26h 3m"), listOf(-5L, 59, 60, 3599, 3600, 26 * 3600 + 3 * 60 + 9).map(::shortElapsed))
  }

  @Test
  fun `a done row says the project and the lines it changed, and with none the agent`() {
    fun row(t: J3Thread) = threadsPanelState(listOf(t), now).groups.single().rows.single()
    val counted = row(thread("A", "/x/alpha", ThreadState.IDLE).copy(linesAdded = 486, linesRemoved = 5, branch = "j3/paste-fix", finishedAt = now - 60_000))
    // The counts are drawn after the project, in their own colours.
    assertEquals(listOf("j3/paste-fix", 486 to 5, "1m"), listOf(counted.subtitle, counted.lines, counted.time))
    assertEquals("", row(thread("A", "/x/alpha", ThreadState.IDLE)).subtitle)
    assertEquals("Title A", row(thread("A", "/x/alpha", ThreadState.IDLE)).title)
  }

  @Test
  fun `grouped by project, the done threads are under their project and the other sections stay`() = j3.withTempHome { home ->
    val scratch = home.resolve("scratch/2026-11-26-abc").toString()
    val threads = listOf(
      thread("S", scratch, ThreadState.IDLE),
      thread("W", scratch, ThreadState.WORKING),
      thread("B", "/x/beta", ThreadState.IDLE).copy(branch = "j3/site-favourites"),
      thread("A", "/x/alpha", ThreadState.IDLE),
      thread("D", scratch, ThreadState.SETTLED),
      thread("E", "/x/beta", ThreadState.WAITING),
    )
    // The caller finds the threads with no project: the builder reads no file.
    val scratchIds = setOf("S", "W", "D")
    val state = threadsPanelState(threads, now, byProject = true, scratchIds = scratchIds)
    assertEquals(listOf("Needs you", "Working", "alpha", "beta", "Scratch", "Settled"), state.groups.map { it.title })
    assertEquals(listOf("E", "W", "A", "B", "S", "D"), state.groups.flatMap { it.rows }.map { it.threadId })
    // Under its project's heading a row says its branch and the agent, as before.
    assertEquals("j3/site-favourites", state.groups[3].rows.single().subtitle)
    // Where a row is not under its project's heading it says where it belongs; for a thread with no project that is "Scratch".
    assertEquals("No project" to null, state.groups[1].rows.single().let { it.projectLabel to it.projectMark })
    // Not grouped: one section, and each row says its project.
    val flat = threadsPanelState(threads, now, scratchIds = scratchIds)
    assertEquals(listOf("Needs you", "Working", "Done", "Settled"), flat.groups.map { it.title })
    assertEquals(listOf("No project", "beta", "alpha"), flat.groups[2].rows.map { it.projectLabel })
  }

  // --- the draft row, and finding the open thread -------------------------------------------------------------------------

  private fun draft(id: String, project: String = "/x/alpha") = J3Thread(id, "New thread", project, "replay", null, ThreadState.IDLE, null, 0, 0)

  @Test
  fun `a thread with no message yet is a draft row above every section, and is in no section's count`() {
    val state = threadsPanelState(listOf(thread("W", "/x/alpha", ThreadState.WORKING), draft("N"), thread("B", "/x/alpha", ThreadState.IDLE), draft("P").copy(pinned = true)), now)
    assertEquals(listOf(DRAFT_ID, WORKING_ID, DONE_ID), state.groups.map { it.id })
    assertEquals(listOf(false, true, true), state.groups.map { it.headed })
    val row = state.groups[0].rows.first()
    assertEquals(listOf("New thread", "draft", "not started", "", RowKind.DRAFT), listOf(row.title, row.chip, row.subtitle, row.time, row.kind))
    // A pinned draft is a draft: there is nothing of it to keep at the top yet.
    assertEquals(listOf("N", "P"), state.groups[0].rows.map { it.threadId })
    assertEquals(listOf("B"), state.groups[2].rows.map { it.threadId })
    assertEquals(0 to 1, state.needsYouCount to state.workingCount)
    // Next and Previous thread go through it, and a search finds it.
    assertEquals(listOf("N", "P", "W", "B"), shownThreadIds(state, collapsed = INITIALLY_COLLAPSED))
    assertEquals(listOf(DRAFT_ID), state.search("new thr").groups.map { it.id })
  }

  @Test
  fun `a thread is a draft until its first message - a turn that runs, ended, or a session of the agent ends that`() {
    assertTrue(isDraft(draft("N")))
    assertEquals(false, isDraft(draft("N").copy(turnStartedAt = 5, state = ThreadState.WORKING)))
    assertEquals(false, isDraft(draft("N").copy(turnStartedAt = 5)))
    assertEquals(false, isDraft(draft("N").copy(finishedAt = 9, outcome = TurnOutcome.FAILED)))
    assertEquals(false, isDraft(draft("N").copy(sessionId = "s")))
    assertEquals(false, isDraft(draft("N").copy(state = ThreadState.SETTLED)))
    // A conversation that was cut back has no session until its next message, and is no draft: also one of a
    // record from before the end of a turn was kept.
    assertEquals(false, isDraft(draft("N").copy(handoffDue = true)))
    // A settled thread that never had a message is with the settled.
    assertEquals(listOf(SETTLED_ID), threadsPanelState(listOf(draft("N").copy(state = ThreadState.SETTLED)), now).groups.map { it.id })
  }

  @Test
  fun `the open thread is found by its section and its place there, and by its place among what the list draws`() {
    val state = threadsPanelState(listOf(
      draft("N"), thread("W", "/x/alpha", ThreadState.WORKING), thread("B", "/x/alpha", ThreadState.IDLE), thread("C", "/x/alpha", ThreadState.IDLE),
      thread("S", "/x/alpha", ThreadState.SETTLED), thread("T", "/x/alpha", ThreadState.SETTLED),
    ), now)
    assertEquals(DRAFT_ID to 0, locateTarget(state, "N"))
    assertEquals(DONE_ID to 1, locateTarget(state, "C"))
    assertEquals(SETTLED_ID to 1, locateTarget(state, "T"))
    assertEquals(null, locateTarget(state, "gone"))
    assertEquals(null, locateTarget(state, null))
    // What the list draws, from the top: the draft row (no head), a head and a row, a head and two rows, a head and two rows.
    fun items(collapsed: Set<String>) = threadListItems(state, "", collapsed, closedKids = emptySet())
    assertEquals(0, listIndex(items(emptySet()), "N"))
    assertEquals(2, listIndex(items(emptySet()), "W"))
    assertEquals(5, listIndex(items(emptySet()), "C"))
    assertEquals(8, listIndex(items(emptySet()), "T"))
    // A closed section before it draws its head only.
    assertEquals(6, listIndex(items(setOf(DONE_ID)), "T"))
    assertEquals(null, listIndex(items(emptySet()), "nothing"))
  }

  @Test
  fun `each press of Locate is a request of its own, and only the request that ended is taken away`() {
    val first = LocateRequest("A", 1)
    val again = LocateRequest("A", 2)
    // The same thread asked for twice: two requests, so the second one is carried out too.
    assertTrue(first != again)
    assertEquals(null, afterLocated(first, first))
    // The first ended, by itself or because the user scrolled, after the second was made: the second stays.
    assertEquals(again, afterLocated(again, first))
    assertEquals(null, afterLocated(null, first))
  }

  @Test
  fun `a filter by project that leaves a section empty leaves its head out`() {
    val threads = listOf(thread("W", "/x/alpha", ThreadState.WORKING), thread("E", "/x/beta", ThreadState.WAITING), thread("B", "/x/beta", ThreadState.IDLE), thread("S", "/x/alpha", ThreadState.SETTLED))
    assertEquals(listOf(NEEDS_YOU_ID, WORKING_ID, DONE_ID, SETTLED_ID), threadsPanelState(threads, now).groups.map { it.id })
    assertEquals(listOf(WORKING_ID, SETTLED_ID), threadsPanelState(shownInProject(threads, "/x/alpha"), now).groups.map { it.id })
    assertEquals(listOf(NEEDS_YOU_ID, DONE_ID), threadsPanelState(shownInProject(threads, "/x/beta"), now).groups.map { it.id })
    // The field too.
    assertEquals(listOf(DONE_ID), threadsPanelState(threads, now).search("title b").groups.map { it.id })
  }

  // --- the three lines of a row --------------------------------------------------------------------------------------

  @Test
  fun `line one says the project with its dot, line two the title, line three the branch or what is more urgent`() = j3.withTempHome { home ->
    fun row(t: J3Thread, waiting: Map<String, Waiting> = emptyMap()) =
      threadsPanelState(listOf(t), now, waiting = waiting, scratchIds = setOf(t.id).filterTo(HashSet()) { j3.threads.Scratch.isScratch(t.projectPath) }).groups.single().rows.single()
    // Working in a worktree j3 made: the branch, with the mark of a worktree.
    val tree = row(thread("A", "/x/alpha", ThreadState.WORKING).copy(branch = "wt/cleanup", worktreePath = "/w/alpha/cleanup", title = "Worktree cleanup"))
    assertEquals(listOf("alpha", "Worktree cleanup", "wt/cleanup", true), listOf(tree.projectLabel, tree.title, tree.subtitle, tree.worktree))
    assertEquals(projectColor("alpha"), tree.projectMark)
    // On the project's own checkout j3 knows no branch: the line has none, and no mark.
    val own = row(thread("A", "/x/alpha", ThreadState.WORKING))
    assertEquals("" to false, own.subtitle to own.worktree)
    // Needs you: what it waits for takes the place of the branch.
    val waits = row(thread("A", "/x/alpha", ThreadState.WAITING).copy(branch = "wt/cleanup", worktreePath = "/w"), mapOf("A" to Waiting("Approval", "gradlew test")))
    assertEquals(listOf("gradlew test", false, "Approval"), listOf(waits.subtitle, waits.worktree, waits.chip))
    // Nothing more urgent is known: the branch.
    val waitsOnly = row(thread("A", "/x/alpha", ThreadState.WAITING).copy(branch = "wt/cleanup", worktreePath = "/w"))
    assertEquals("wt/cleanup" to true, waitsOnly.subtitle to waitsOnly.worktree)
    // Done: the branch, and the lines after it.
    val done = row(thread("A", "/x/alpha", ThreadState.IDLE).copy(branch = "j3/paste-fix", worktreePath = "/w", linesAdded = 486, linesRemoved = 5))
    assertEquals(listOf("j3/paste-fix", true, 486 to 5), listOf(done.subtitle, done.worktree, done.lines))
    // A thread with no project: a dot of no colour, the words, and no branch.
    val scratch = row(thread("S", home.resolve("scratch/2026-11-26-abc").toString(), ThreadState.IDLE).copy(branch = "x"))
    assertEquals(listOf("No project", null, "", false), listOf(scratch.projectLabel, scratch.projectMark, scratch.subtitle, scratch.worktree))
    // It is still found by the word it was found by before.
    assertEquals("Scratch", scratch.project)
    // A long title and a long branch are kept whole: the row cuts them where its width ends, the parts at the right stay.
    val long = row(thread("A", "/x/alpha", ThreadState.IDLE).copy(title = "t".repeat(300), branch = "b".repeat(300)))
    assertEquals(300 to 300, long.title.length to long.subtitle.length)
  }

  @Test
  fun `the agent's mark is two letters of its name, the mark j3 has for the few names it knows, and its tooltip the agent and the model`() {
    val row = threadsPanelState(listOf(thread("A", "/x/alpha", ThreadState.IDLE).copy(modelId = "replay-slow")), now).groups.single().rows.single()
    assertEquals("Re" to "Replay · replay-slow", row.agentMark to row.agentTip)
    assertEquals("Replay", threadsPanelState(listOf(thread("A", "/x/alpha", ThreadState.IDLE)), now).groups.single().rows.single().agentTip)
    assertEquals(listOf("Cl", "Cx", "Cx", "Sp", "Co", "X", "?"), listOf("Claude Code", "codex", " Codex ", "Superpowers", "Copilot", "x", "  ").map(::agentMark))
  }

  @Test
  fun `a project's dot has one colour of the palette, the same each time, and projects differ`() {
    assertEquals(projectColor("alpha"), projectColor("alpha"))
    for (name in listOf("alpha", "beta", "j3", "postplan", "", "Ünïcode", "x".repeat(1000))) assertTrue(projectColor(name) in j3.ui.kit.KitColor.projects.indices, name)
    // Not all in one place.
    assertTrue(listOf("alpha", "beta", "j3", "postplan", "dev-repo", "site", "api", "docs").map(::projectColor).toSet().size >= 4)
    // Kept between starts: the place does not come from anything that changes with the run.
    assertEquals(listOf(projectColor("j3"), projectColor("postplan")), listOf("j3", "postplan").map { name -> Math.floorMod(name.fold(7) { sum, c -> sum * 31 + c.code }, j3.ui.kit.KitColor.projects.size) })
    assertTrue(j3.ui.kit.KitColor.projects.size >= 6)
  }

  // --- what a waiting thread waits for --------------------------------------------------------------------------------

  private val allow = listOf(j3.agents.PermissionChoice("allow", "Allow", true))
  private fun tool(key: String, title: String, kind: String) = j3.threads.TranscriptItem.ToolCall(key, title, kind, j3.agents.ToolStatus.PENDING)
  private fun ask(key: String, toolKey: String, title: String, kind: String?) = j3.threads.TranscriptItem.Permission(key, toolKey, title, allow, kind = kind)
  /** What [waitingOf] gives, by its mark and its words only. */
  private fun waitingSaid(thread: J3Thread, items: List<j3.threads.TranscriptItem>) = waitingOf(thread, items, now)?.let { Waiting(it.chip, it.what) }

  @Test
  fun `an approval names the command by its first two words, without the folder and the dot-slash`() {
    val waits = thread("A", "/x/alpha", ThreadState.WAITING)
    // The command the agent handed its tool, as Claude's adapter names it.
    val items = listOf(tool("t1", "./gradlew test --tests ComposerPasteTest", "execute"), ask("p1", "t1", "Run the new test?", "execute").copy(command = "./gradlew test --tests ComposerPasteTest"))
    assertEquals(Waiting("Approval", "gradlew test"), waitingSaid(waits, items))
    assertEquals(listOf("gradlew test", "git status", "ls", "npm run", "", "bazel.cmd test"),
                 listOf("./gradlew test --tests X", "/usr/bin/git status --short", "ls", "  npm   run build\nrm -rf /", "  ", "./bazel.cmd test //x").map(::commandWords))
    // A command the request does not match is not named by the tool call's words.
    assertEquals(Waiting("Approval", "run a command"), waitingSaid(waits, listOf(tool("t1", "ls", "read"), ask("p1", "t1", "Run?", "execute").copy(kindMismatch = true))))
    // An older request that was answered is not what the thread waits for.
    val two = listOf(tool("t1", "./gradlew test", "execute"), ask("p1", "t1", "Run?", "execute").copy(resolved = true), tool("t2", "Edit Composer.kt", "edit"), ask("p2", "t2", "Edit a file?", "edit"))
    assertEquals(Waiting("Approval", "Edit Composer.kt"), waitingSaid(waits, two))
    // Nothing open in the transcript yet: the mark alone.
    assertEquals(Waiting("Approval", null), waitingSaid(waits, emptyList()))
    // A character that is not drawn is shown by its number, as the card shows it.
    assertEquals(Waiting("Approval", "r⟨U+00AD⟩m -rf"), waitingSaid(waits, listOf(tool("t1", "r\u00ADm -rf /", "execute"), ask("p1", "t1", "Run?", "execute").copy(command = "r\u00ADm -rf /"))))
    // No command named: the words of the call, not its first two words as if they were a command.
    assertEquals(Waiting("Approval", "Run echo hello"), waitingSaid(waits, listOf(tool("t1", "Run echo hello", "execute"), ask("p1", "t1", "", "execute"))))
    assertEquals(Waiting("Approval", "Edit a⟨U+200B⟩.kt"), waitingSaid(waits, listOf(tool("t1", "Edit a\u200B.kt", "edit"), ask("p1", "t1", "Edit?", "edit"))))
    assertEquals(null, waitingSaid(thread("A", "/x/alpha", ThreadState.WORKING), items))
  }

  @Test
  fun `a question is said by its first words, without the marks of Markdown, and a plan to review as a plan`() {
    val asks = thread("A", "/x/alpha", ThreadState.WAITING).copy(question = true)
    val question = j3.threads.TranscriptItem.Question("q1", "## Which **port** should the `server` use?\nThe default is 8080.", emptyList())
    assertEquals(Waiting("Question", "Which port should the server use?"), waitingSaid(asks, listOf(question)))
    assertEquals(Waiting("Question", null), waitingSaid(asks, listOf(question.copy(resolved = true))))
    // j3's own question about the setup scripts is a question too.
    val setup = j3.threads.TranscriptItem.Permission("setup-t1", "", "Run this repository's setup scripts in the new worktree?", allow)
    assertEquals(Waiting("Question", "Run this repository's setup scripts in the new…"), waitingSaid(asks, listOf(setup)))
    val plan = listOf(tool("t1", "Ready to code?", "switch_mode"), ask("p1", "t1", "Ready to code?\n1. The plan", "switch_mode"))
    assertEquals(Waiting("Plan", "plan ready for review"), waitingSaid(thread("A", "/x/alpha", ThreadState.WAITING), plan))
  }

  @Test
  fun `the first words of a text are one line, cut at a word`() {
    assertEquals("Fix the build", firstWords("\n  Fix the build\nand more", 48))
    assertEquals("Read the link and the code", firstWords("- Read [the link](https://example.com/x) and *the* _code_", 48))
    assertEquals("snake_case stays, 2 * 3 too", firstWords("snake_case stays, 2 * 3 too", 48))
    assertEquals("One two three…", firstWords("One two three four five", 15))
    assertEquals("", firstWords("  \n ", 48))
  }

  @Test
  fun `a very long line from an agent costs no more than a short one`() {
    // Each of these made the shortening look through the whole line again and again.
    val hostile = listOf("[".repeat(200_000), "[a](".repeat(50_000), "*_".repeat(100_000), "word ".repeat(100_000))
    val started = System.nanoTime()
    for (text in hostile) {
      assertTrue(firstWords(text, 48).length <= 49)
      assertTrue(commandWords(text).length <= 49)
    }
    assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000, "took ${(System.nanoTime() - started) / 1_000_000} ms")
    // What is shown of a long line is the same as before.
    assertEquals("One two three…", firstWords("One two three four five " + "x".repeat(10_000), 15))
    assertEquals("gradlew test", commandWords("./gradlew test " + "--tests X ".repeat(50_000)))
  }

  @Test
  fun `only the start of a text is looked at for its first line`() {
    assertEquals("Fix the build", lineLookedAt("\n  Fix the build  \nand more"))
    // The line is cut, and a text is not looked through past its start for the end of a line.
    assertEquals(400, lineLookedAt("x".repeat(5_000_000)).length)
    assertEquals("", lineLookedAt(" ".repeat(5_000) + "late"))
    assertEquals("", lineLookedAt(""))
  }

  @Test
  fun `an idle row carries the lines its thread added and removed, a working row and a row without counts carry none`() {
    fun rows(vararg threads: J3Thread) = threadsPanelState(threads.toList()).groups.flatMap { it.rows }.associate { it.threadId to it.lines }
    val counted = thread("A", "/x/alpha", ThreadState.IDLE).copy(linesAdded = 48, linesRemoved = 6, branch = "j3/site-favourites")
    assertEquals(48 to 6, rows(counted)["A"])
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
    assertEquals(listOf("Pinned", "Working", "Done", "Settled"), state.groups.map { it.title })
    assertEquals(listOf("B", "D"), state.groups[0].rows.map { it.threadId })
    // A row says where it belongs.
    assertEquals(listOf("alpha", "beta"), state.groups[0].rows.map { it.projectLabel })
    assertEquals(listOf("C"), state.groups[2].rows.map { it.threadId })
    // In its own section the heading says it; the row carries no mark.
    assertEquals(listOf(false, false), state.groups[0].rows.map { it.pinMark })
    // Without a pinned thread the section is not there.
    assertEquals(listOf("Working", "Done", "Settled"), threadsPanelState(threads.map { it.copy(pinned = false) }).groups.map { it.title })
  }

  @Test
  fun `pinned threads that are not settled stand at the very top keeping their live state, and settling moves a pinned thread to Settled`() {
    val state = threadsPanelState(listOf(
      thread("A", "/x/alpha", ThreadState.WORKING).copy(pinned = true),
      thread("B", "/x/alpha", ThreadState.WAITING).copy(pinned = true),
      thread("C", "/x/alpha", ThreadState.SETTLED).copy(pinned = true),
      thread("D", "/x/alpha", ThreadState.SETTLED),
      failed("F").copy(pinned = true),
      thread("W", "/x/beta", ThreadState.WORKING),
      thread("N", "/x/beta", ThreadState.WAITING),
    ), now)
    assertEquals(listOf("Pinned", "Needs you", "Working", "Settled"), state.groups.map { it.title })
    // All non-settled pinned threads stay in Pinned at the very top and keep their live RowKind and status.
    assertEquals(
      listOf(Triple("A", RowKind.WORKING, false), Triple("B", RowKind.NEEDS_YOU, false), Triple("F", RowKind.NEEDS_YOU, false)),
      state.groups[0].rows.map { Triple(it.threadId, it.kind, it.pinMark) },
    )
    assertEquals(listOf(ThreadStatus.WORKING, ThreadStatus.APPROVAL, ThreadStatus.FAILED), state.groups[0].rows.map { it.status })
    // Unpinned live threads stand below Pinned without duplicating pinned ones.
    assertEquals(listOf("N" to false), state.groups[1].rows.map { it.threadId to it.pinMark })
    assertEquals(listOf("W" to false), state.groups[2].rows.map { it.threadId to it.pinMark })
    // Settling a pinned thread moves it to Settled, carrying the pin mark.
    assertEquals(listOf("C" to true, "D" to false), state.groups[3].rows.map { it.threadId to it.pinMark })
    // Bottom-bar counts and needsYouId still include pinned live threads.
    assertEquals(3, state.needsYouCount)
    assertEquals(2, state.workingCount)
    assertEquals("2 working · 3 need you", state.summary)
    assertTrue(state.needsYouId in setOf("B", "N"))
  }

  @Test
  fun `searching keeps the Pinned section for the pinned rows it finds`() {
    val state = threadsPanelState(listOf(
      thread("A", "/x/alpha", ThreadState.IDLE).copy(pinned = true, title = "Share links"),
      thread("B", "/x/alpha", ThreadState.IDLE).copy(pinned = true, title = "Other"),
      thread("C", "/x/alpha", ThreadState.IDLE).copy(title = "Share again"),
    ))
    val found = state.search("share")
    assertEquals(listOf("Pinned", "Done"), found.groups.map { it.title })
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
    ), byProject = true)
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
    assertEquals(listOf("Pinned", "Done"), threadsPanelState(shownInProject(threads, "/x/alpha")).groups.map { it.title })
  }

  @Test
  fun `no threads gives no groups`() {
    assertTrue(threadsPanelState(emptyList()).groups.isEmpty())
  }

  // --- status vocabulary ---------------------------------------------------------------------------------------------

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
    assertEquals("1m", time(thread("A", "/x", ThreadState.WAITING).copy(turnStartedAt = now - 72_000)))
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

  // --- undo after settling --------------------------------------------------------------------------------------------

  @Test
  fun `a thread asked for on a branch that is gone - the bar says so, and offers no undo`() {
    assertEquals(SettleBar("A", "Branch j3/draft-links is no longer there.", canUndo = false), branchGoneBar("A", "j3/draft-links"))
    val long = "j3/" + "x".repeat(200)
    assertEquals("Branch j3/" + "x".repeat(37) + "\u2026 is no longer there.", branchGoneBar("A", long).text)
    assertEquals("Branch $long is no longer there.", branchGoneBar("A", long).full)
    // A name is one line of plain text in the bar, whatever a ref can hold.
    assertEquals("Branch a b is no longer there.", branchGoneBar("A", "a\nb").text)
  }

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
  fun `a branch that could not be looked up is not called gone`() {
    assertEquals(branchGoneBar("A", "j3/x"), branchBar("A", "j3/x", exists = false))
    assertEquals(SettleBar("A", "j3 could not tell whether branch j3/x is still there.", canUndo = false), branchBar("A", "j3/x", exists = null))
    assertEquals(null, branchBar("A", "j3/x", exists = true))
  }

  @Test
  fun `a line the bar only says is no settling - news of the thread's settling still comes after it`() {
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
    try {
      val bars = SettleBars(scope, 60_000)
      val settlement = bars.show(settleBar("A", "First", worktreeRemoved = false))
      val gone = branchGoneBar("A", "j3/first")
      bars.say(gone)
      assertEquals(gone, bars.bar.value)
      val removed = settleBar("A", "First", worktreeRemoved = true)
      bars.showLater(removed, settlement)
      assertEquals(removed, bars.bar.value)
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
    // The heads of the sections say the same numbers.
    assertEquals(listOf(NEEDS_YOU_ID to 1, WORKING_ID to 2, DONE_ID to 1), state.groups.map { it.id to it.rows.size })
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
    assertEquals(listOf("Limited", "resets in 1h 12m", "resets in 1h 12m"), listOf(row.statusLabel, row.note, row.subtitle))
    assertEquals(false, row.live)
    assertEquals("", threadsPanelState(listOf(limited(until = null)), now).groups.single().rows.single().note)
    val over = threadsPanelState(listOf(limited(until = now / 1000 - 1)), now).groups.single().rows.single()
    assertEquals("" to "", over.statusLabel to over.note)
    assertEquals("", threadsPanelState(listOf(idle()), now).groups.single().rows.single().note)
  }

  @Test
  fun `a limited thread needs the user until the limit resets`() {
    assertEquals("1 needs you" to "A", threadsPanelState(listOf(limited()), now).let { it.summary to it.needsYouId })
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
    assertEquals(listOf("Done", "Settled"), found.groups.map { it.title })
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
      SubagentRow("k1", "Task k1", ThreadStatus.WORKING, "Working", "1m"),
      SubagentRow("k3", "Task k3", ThreadStatus.FAILED, "Failed", "12s"),
      SubagentRow("k4", "Task k4", ThreadStatus.APPROVAL, "Needs you", ""),
    ), row.children)
    assertEquals("4 subagents", row.subtitle)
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
    assertEquals(listOf("3 subagents ran", "1 subagent ran", ""), row.map { it.subtitle })
    assertTrue(row.all { it.children.isEmpty() })
    // One that failed stays under the thread after the turn; a settled thread shows none.
    val failed = thread("D", "/x/alpha", ThreadState.IDLE).copy(subagents = listOf(sub("k1", j3.threads.SubagentState.FAILED, endedAt = 2_000), sub("k2", j3.threads.SubagentState.DONE, endedAt = 2_000)))
    assertEquals(listOf("k1"), threadsPanelState(listOf(failed)).groups.single().rows.single().children.map { it.key })
    assertEquals("2 subagents", threadsPanelState(listOf(failed)).groups.single().rows.single().subtitle)
    assertEquals(emptyList<SubagentRow>(), threadsPanelState(listOf(failed.copy(state = ThreadState.SETTLED))).groups.single().rows.single().children)
  }

  @Test
  fun `while a background subagent runs the row says how many run, and after the end how many ran`() {
    fun said(thread: J3Thread) = threadsPanelState(listOf(thread), nowMs = now).groups.single().rows.single().let { it.status to it.subtitle }
    // The turn had one subagent, and it still runs in the background.
    val one = behind().copy(subagentsRan = 1, branch = "main")
    assertEquals(ThreadStatus.WORKING to "1 subagent running · main", said(one))
    assertEquals("1 subagent ran · main", said(one.copy(live = j3.threads.LiveCounts(subagents = 0))).second)
    // Those that run are counted, not all that the turn had.
    assertEquals("2 subagents running", said(behind(agents = 2).copy(subagentsRan = 3)).second)
    // One of the turn failed and stays in the list: what still runs is said.
    val failed = sub("k1", j3.threads.SubagentState.FAILED, endedAt = 2_000)
    assertEquals("1 subagent running", said(behind().copy(subagents = listOf(failed, sub("k2", j3.threads.SubagentState.DONE, endedAt = 2_000)))).second)
    // A new turn that has no subagent of its own yet.
    val next = thread("A", "/x/alpha", ThreadState.WORKING).copy(turnStartedAt = 0, live = j3.threads.LiveCounts(subagents = 1))
    assertEquals("1 subagent running", said(next).second)
    // The subagents of a turn that runs are counted as before. A settled thread runs nothing.
    assertEquals("1 subagent", said(next.copy(subagents = listOf(sub("k1", j3.threads.SubagentState.RUNNING)))).second)
    assertEquals("1 subagent ran", said(one.copy(state = ThreadState.SETTLED, branch = null)).second)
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
  fun `Codex children keep their clocks across turns only while followed`() {
    val child = sub("launch", j3.threads.SubagentState.RUNNING, task = "emptysearch", startedAt = now - 42_000)
    val parent = behind().copy(agentId = "codex", subagents = listOf(child))
    fun panel(thread: J3Thread) = threadsPanelState(listOf(thread), nowMs = now)
    fun children(thread: J3Thread) = panel(thread).groups.single().rows.single().children
    val expected = listOf(SubagentRow("launch", "emptysearch", ThreadStatus.WORKING, "Working", "42s"))
    assertEquals(expected, children(parent.copy(state = ThreadState.WORKING)))
    assertEquals(expected, children(parent))
    assertTrue(panel(parent).ticking)
    assertTrue(children(parent.copy(live = j3.threads.LiveCounts(subagents = 0))).isEmpty())
    assertTrue(children(parent.copy(agentId = "claude")).isEmpty())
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

  @Test
  fun `a thread whose turn has a running check says so in its third line, and one that has had a check carries two marks`() {
    val check = j3.threads.SubagentInfo("t1-tool-a", "Check the change", "codex:codex-rescue", j3.threads.SubagentState.RUNNING, startedAt = 0)
    val working = thread("A", "/x/alpha", ThreadState.WORKING).copy(turnStartedAt = 0, branch = "main", subagents = listOf(check), checkedBy = listOf("Codex"))
    val row = threadsPanelState(listOf(working)).groups.single().rows.single()
    assertEquals("Codex checking · 1 subagent · main", row.subtitle)
    assertEquals("Re", row.agentMark)
    assertEquals(listOf("Cx" to "Checked by Codex"), row.checkMarks)
    // When the check has ended the line says the count as before, and the marks stay.
    val done = working.copy(state = ThreadState.IDLE, subagents = emptyList(), subagentsRan = 1)
    val after = threadsPanelState(listOf(done)).groups.single().rows.single()
    assertEquals("1 subagent ran · main", after.subtitle)
    assertEquals(listOf("Cx" to "Checked by Codex"), after.checkMarks)
    // A thread nobody checked has its own mark only; a list left by a turn j3 did not see end says nothing of a check.
    assertEquals(emptyList<Pair<String, String>>(), threadsPanelState(listOf(thread("B", "/x/alpha", ThreadState.IDLE))).groups.single().rows.single().checkMarks)
    val left = working.copy(state = ThreadState.IDLE)
    assertTrue(!threadsPanelState(listOf(left)).groups.single().rows.single().subtitle.contains("checking"))
  }

  @Test
  fun `a settled thread that kept its worktree says why in the tooltip of its row, in the words of the settle bar`() {
    val kept = thread("D", "/x/beta", ThreadState.SETTLED).copy(worktreePath = "/w/d", branch = "j3/d")
    val why = mapOf("D" to "2 uncommitted or untracked files.", "E" to "It is a link to another place.", "F" to "1 commit that exists nowhere else")
    fun tip(thread: J3Thread) = threadsPanelState(listOf(thread), now, kept = why).groups.single().rows.single().tip
    assertEquals("Worktree kept: 2 uncommitted or untracked files", tip(kept))
    assertEquals("worktree kept: 2 uncommitted or untracked files", worktreeKept("2 uncommitted or untracked files."))
    assertTrue(settleBar("D", "T", worktreeRemoved = false, kept = "2 uncommitted or untracked files.").text.endsWith(worktreeKept("2 uncommitted or untracked files.")))
    // A thread with no worktree kept none, and a thread that is open again is not a settled one.
    assertEquals("", tip(thread("E", "/x/beta", ThreadState.SETTLED)))
    assertEquals("", tip(thread("F", "/x/beta", ThreadState.IDLE).copy(worktreePath = "/w/f", branch = "j3/f")))
    // Nothing is known of a thread that was settled before this start and not looked at yet.
    assertEquals("", tip(thread("G", "/x/beta", ThreadState.SETTLED).copy(worktreePath = "/w/g")))
  }

  @Test
  fun `the reasons of a clean-up plan are those of the settled threads whose worktrees are kept`() {
    fun item(id: String, cause: j3.worktrees.CleanupCause, keep: String?, gone: Boolean = false) =
      j3.worktrees.CleanupItem(j3.worktrees.MadeWorktree(id, "T", "/x/repo", "/w/$id", "j3/$id", cause), keep, gone)
    val plan = listOf(
      item("A", j3.worktrees.CleanupCause.SETTLED, "1 commit that exists nowhere else"), item("B", j3.worktrees.CleanupCause.SETTLED, null),
      item("C", j3.worktrees.CleanupCause.SETTLED, null, gone = true),
    ) + j3.worktrees.CleanupCause.entries.filter { it != j3.worktrees.CleanupCause.SETTLED }.map { item("X$it", it, "kept for another cause") }
    assertEquals(mapOf("A" to "1 commit that exists nowhere else"), j3.worktrees.keptReasons(plan))
  }

  @Test
  fun `a row carries the colour label of its thread, by the label's name`() {
    val labelled = thread("A", "/x/alpha", ThreadState.IDLE).copy(finishedAt = 5, outcome = TurnOutcome.DONE, label = " green ")
    val plain = thread("B", "/x/alpha", ThreadState.IDLE).copy(finishedAt = 5, outcome = TurnOutcome.DONE, label = "Mauve")
    val rows = threadsPanelState(listOf(labelled, plain), nowMs = now).groups.flatMap { it.rows }.associateBy { it.threadId }
    assertEquals("Green", rows.getValue("A").label)
    assertEquals(null, rows.getValue("B").label)
  }

  @Test
  fun `a row is unread when its thread is, and the thread in front only when the user asked for it`() {
    fun done(id: String) = thread(id, "/x/alpha", ThreadState.IDLE).copy(finishedAt = 50, outcome = TurnOutcome.DONE, readAt = 40)
    val threads = listOf(done("A"), done("B"), done("C").copy(readAt = 60), done("D").copy(readAt = 60, unreadWhenLeft = true), done("E").copy(state = ThreadState.SETTLED))
    val rows = threadsPanelState(threads, nowMs = now, selectedId = "B").groups.flatMap { it.rows }.associateBy { it.threadId }
    assertEquals(mapOf("A" to true, "B" to false, "C" to false, "D" to true, "E" to false), rows.mapValues { it.value.unread })
    // Marked unread while in front: said at once.
    assertEquals(true, threadsPanelState(threads, nowMs = now, selectedId = "D").groups.flatMap { it.rows }.first { it.threadId == "D" }.unread)
  }

  @Test
  fun `the filter narrows by project, by label and by unread, each alone and together`() {
    fun done(id: String, project: String, label: String? = null, unread: Boolean = false) =
      thread(id, project, ThreadState.IDLE).copy(finishedAt = 50, outcome = TurnOutcome.DONE, readAt = if (unread) 40 else 60, label = label)
    val threads = listOf(
      done("a-plain", "/x/alpha"), done("a-red", "/x/alpha", "Red"), done("a-red-unread", "/x/alpha", "Red", unread = true), done("a-unread", "/x/alpha", unread = true),
      done("b-red", "/x/beta", "Red"), done("b-green-unread", "/x/beta", "Green", unread = true), done("b-plain", "/x/beta"),
    )
    fun ids(project: String? = null, labels: Set<String> = emptySet(), unreadOnly: Boolean = false, inFront: String? = null) =
      filterThreads(threads, project, labels, unreadOnly, inFront).map { it.id }
    // Nothing chosen: every thread.
    assertEquals(threads.map { it.id }, ids())
    // Each alone.
    assertEquals(listOf("a-plain", "a-red", "a-red-unread", "a-unread"), ids(project = "/x/alpha"))
    assertEquals(listOf("a-red", "a-red-unread", "b-red"), ids(labels = setOf("Red")))
    assertEquals(listOf("a-red-unread", "a-unread", "b-green-unread"), ids(unreadOnly = true))
    // Several labels: any of them.
    assertEquals(listOf("a-red", "a-red-unread", "b-red", "b-green-unread"), ids(labels = setOf("Red", "green")))
    // Two together.
    assertEquals(listOf("a-red", "a-red-unread"), ids(project = "/x/alpha", labels = setOf("Red")))
    assertEquals(listOf("a-red-unread", "a-unread"), ids(project = "/x/alpha", unreadOnly = true))
    assertEquals(listOf("a-red-unread"), ids(labels = setOf("Red"), unreadOnly = true))
    assertEquals(listOf("b-green-unread"), ids(labels = setOf("Red", "Green"), unreadOnly = true, project = "/x/beta"))
    // All three.
    assertEquals(listOf("a-red-unread"), ids(project = "/x/alpha", labels = setOf("Red"), unreadOnly = true))
    assertEquals(emptyList<String>(), ids(project = "/x/beta", labels = setOf("Red"), unreadOnly = true))
    // The thread in front is seen as it happens: it is not unread, whatever its times say.
    assertEquals(listOf("a-unread", "b-green-unread"), ids(unreadOnly = true, inFront = "a-red-unread"))
    // A pinned thread of another project stays at the top of a project's list, only while it passes the other choices.
    val pinned = threads + done("b-pinned-red", "/x/beta", "Red").copy(pinned = true)
    assertEquals(listOf("a-plain", "a-red", "a-red-unread", "a-unread", "b-pinned-red"), filterThreads(pinned, "/x/alpha").map { it.id })
    assertEquals(listOf("a-red", "a-red-unread", "b-pinned-red"), filterThreads(pinned, "/x/alpha", setOf("Red")).map { it.id })
    assertEquals(listOf("a-red-unread", "a-unread"), filterThreads(pinned, "/x/alpha", unreadOnly = true).map { it.id })
    // A name that is no label is on no thread.
    assertEquals(emptyList<String>(), ids(labels = setOf("Mauve")))
  }

  @Test
  fun `j3's own workspace folder is no project in the switcher or the title, and its thread is one without a project`() = j3.withTempHome { home ->
    val workspace = home.resolve("workspace").toString()
    val inside = thread("W", workspace, ThreadState.IDLE)
    val choices = projectChoices(listOf(inside, thread("A", "/x/alpha", ThreadState.IDLE)), registered = listOf(workspace, "/x/alpha"))
    assertEquals(listOf(ProjectChoice(null, "All projects", 2), ProjectChoice("/x/alpha", "alpha", 1), ProjectChoice(SCRATCH_PROJECT, "Scratch", 1)), choices)
    assertEquals("Scratch", toolbarTitle(inside).project)
  }

  @Test
  fun `a right press opens the menu of a row, and on macOS so does Control with the left button`() {
    assertEquals(true, opensRowMenu(secondary = true, primary = false, control = false, mac = false))
    assertEquals(true, opensRowMenu(secondary = true, primary = false, control = false, mac = true))
    assertEquals(false, opensRowMenu(secondary = false, primary = true, control = false, mac = true))
    assertEquals(false, opensRowMenu(secondary = false, primary = true, control = true, mac = false))
    assertEquals(true, opensRowMenu(secondary = false, primary = true, control = true, mac = true))
  }

  @Test
  fun `issue 10 - a link to a thread of a removed project gives a bar with Add project for its folder`() {
    val bar = hiddenLinkBar("t1", "/w/shop/")
    assertEquals("This thread belongs to shop, which is not in j3 now.", bar.text)
    assertEquals(false, bar.canUndo)
    assertEquals(BarAct.AddProject("/w/shop/", "t1"), bar.act)
    assertEquals("Add project", bar.act!!.words)
  }

  private fun removedPlaces(path: String) = j3.projects.RemovedPlaces(path, 0, mapOf(j3.workspaces.DEFAULT_ID to 0))

  @Test
  fun `issue 10 - the line of a removal stays 10 s, not 8, and a second removal takes its place with its own Undo`() = kotlinx.coroutines.test.runTest {
    val bars = SettleBars(backgroundScope, 8_000)
    val first = removalBar(removedPlaces("/w/shop"), "shop")
    assertEquals("Removed shop from j3. Its folder was not touched.", first.text)
    assertEquals("Undo", first.act!!.words)
    bars.say(first, REMOVAL_BAR_MS)
    advanceTimeBy(9_000)
    runCurrent()
    assertEquals(first, bars.bar.value)
    val second = removalBar(removedPlaces("/w/web"), "web")
    bars.say(second, REMOVAL_BAR_MS)
    assertEquals(BarAct.UndoRemoval(removedPlaces("/w/web"), "web"), bars.bar.value?.act)
    // The first one's Undo is gone with its line.
    assertFalse(bars.take(first.act!!))
    advanceTimeBy(10_001)
    runCurrent()
    assertNull(bars.bar.value)
  }

  @Test
  fun `issue 10 - an Undo after its time does nothing, and in time it is taken once`() = kotlinx.coroutines.test.runTest {
    val bars = SettleBars(backgroundScope, 8_000)
    val bar = removalBar(removedPlaces("/w/shop"), "shop")
    bars.say(bar, REMOVAL_BAR_MS)
    assertTrue(bars.take(bar.act!!))
    assertNull(bars.bar.value)
    assertFalse(bars.take(bar.act!!))
    bars.say(bar, REMOVAL_BAR_MS)
    advanceTimeBy(10_001)
    runCurrent()
    assertFalse(bars.take(bar.act!!))
  }

  @Test
  fun `issue 10 - a removal with a file that could not be saved says it stays open`() {
    assertEquals("shop is removed. 1 file could not be saved and stays open.", removedUnsaved("shop", 1))
    assertEquals("shop is removed. 2 files could not be saved and stay open.", removedUnsaved("shop", 2))
  }

  @Test
  fun `Codex on 650e2be71fb8 - an Undo pressed after 10 s does nothing even when the timer has not taken the line away yet`() {
    var clock = 0L
    // A timer that never runs: only the time of the press decides.
    val stalled = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.test.StandardTestDispatcher())
    val bars = SettleBars(stalled, 8_000, now = { clock })
    val bar = removalBar(removedPlaces("/w/shop"), "shop")
    bars.say(bar, REMOVAL_BAR_MS)
    clock = 9_999
    assertEquals(bar, bars.bar.value)
    clock = 10_001
    assertFalse(bars.take(bar.act!!))
  }

  @Test
  fun `issue 10 - the line of a removal, of a link and of a failed removal wraps in a narrow panel, the line of a settled thread is one line`() {
    assertEquals(BAR_WRAP_LINES, barMaxLines(removalBar(removedPlaces("/w/shop"), "shop")))
    assertEquals(BAR_WRAP_LINES, barMaxLines(hiddenLinkBar("t1", "/w/shop")))
    assertEquals(BAR_WRAP_LINES, barMaxLines(SettleBar(REMOVAL_BAR, "j3 could not remove shop: projects.json could not be written. Nothing was changed.", canUndo = false)))
    assertEquals(1, barMaxLines(SettleBar("t1", "Settled Fix the price feed", canUndo = true)))
  }
  // --- #25: who started a thread ------------------------------------------------------------------------------------

  private fun rowOf(state: ThreadsPanelState, id: String) = state.groups.flatMap { it.rows }.single { it.threadId == id }

  @Test
  fun `issue 25 - the row of a started thread says Started by its starter, with a link that opens the starter`() {
    val starter = thread("s", "/x/shop", ThreadState.WORKING).copy(title = "Fix the price feed")
    val started = thread("n", "/x/shop", ThreadState.WORKING).copy(title = "Review the price feed", branch = "j3/review", startedBy = j3.threads.StartedBy("s", "Old title"))
    val row = rowOf(threadsPanelState(listOf(starter, started), now), "n")
    // The starter's title as it is now, and its id for the link.
    assertEquals(StarterLink("Fix the price feed", "s"), row.startedBy)
    assertEquals(STARTED_BY, "Started by")
    assertEquals("Open Fix the price feed", starterLinkSaid(row.startedBy!!))
    // A live row says what it does on line 2: the starter is a line of its card, and its Open button.
    assertTrue(tipLines(row).any { it.kind == TipKind.StartedBy }, tipLines(row).toString())
    assertTrue(HoverButton.OpenStarter in hoverButtons(row))
    // The starter's own row names no starter.
    assertNull(rowOf(threadsPanelState(listOf(starter, started), now), "s").startedBy)
  }

  @Test
  fun `issue 25 - a started thread whose starter is gone says Started by its title, with no link`() {
    val started = thread("n", "/x/shop", ThreadState.IDLE).copy(startedBy = j3.threads.StartedBy("gone", "Fix the price feed"))
    val row = rowOf(threadsPanelState(listOf(started), now), "n")
    assertEquals(StarterLink("Fix the price feed", null), row.startedBy)
    // An archived starter is still there: its link stays.
    val archived = thread("s", "/x/shop", ThreadState.IDLE).copy(title = "Fix the price feed", archivedAt = 5)
    val kept = rowOf(threadsPanelState(listOf(archived, started.copy(startedBy = j3.threads.StartedBy("s", "Fix the price feed"))), now), "n")
    assertEquals(StarterLink("Fix the price feed", "s"), kept.startedBy)
  }

  @Test
  fun `issue 25 - a review thread's row is as before, and a thread no agent started names no starter`() {
    val reviewed = thread("a", "/x/shop", ThreadState.IDLE)
    val review = thread("r", "/x/shop", ThreadState.IDLE).copy(reviewOf = j3.review.ReviewOf("a", "Title a", ""))
    val plain = rowOf(threadsPanelState(listOf(reviewed, review), now), "r")
    assertNull(plain.startedBy)
    // Even with a starter written on it, a review row keeps its own second line.
    val marked = rowOf(threadsPanelState(listOf(reviewed, review.copy(startedBy = j3.threads.StartedBy("a", "Title a"))), now), "r")
    assertEquals(plain, marked)
    assertNull(rowOf(threadsPanelState(listOf(reviewed), now), "a").startedBy)
  }
  @Test
  fun `issue 25 - a starter that the filters leave out, or that is archived, keeps its link`() {
    // The starter was read; the started thread was not: `Unread only` shows the started thread alone.
    val starter = thread("s", "/x/shop", ThreadState.IDLE).copy(title = "Fix the price feed", finishedAt = 10, readAt = 20)
    val started = thread("n", "/x/shop", ThreadState.IDLE).copy(finishedAt = 30, startedBy = j3.threads.StartedBy("s", "Fix the price feed"))
    for (everyone in listOf(listOf(starter, started), listOf(starter.copy(archivedAt = 5), started))) {
      // As the list's window calls it: the filtered threads, and every thread the store has.
      val shown = threadsPanelState(filterThreads(j3.threads.listed(everyone) { it.archivedAt }, null, unreadOnly = true), now, known = everyone)
      val rows = shown.groups.flatMap { it.rows }
      assertEquals(listOf("n"), rows.map { it.threadId })
      assertEquals(StarterLink("Fix the price feed", "s"), rows.single().startedBy)
    }
  }

  // --- version A: the row model (#47) ---------------------------------------------------------------------------------

  private fun rowOf(
    t: J3Thread, doing: Map<String, ThreadNow> = emptyMap(), waiting: Map<String, Waiting> = emptyMap(), known: List<J3Thread> = listOf(t),
    selected: String? = null, kept: Map<String, String> = emptyMap(), scratchIds: Set<String> = emptySet(),
  ): ThreadRow = threadsPanelState(listOf(t), nowMs = now, selectedId = selected, waiting = waiting, doing = doing, known = known, kept = kept, scratchIds = scratchIds)
    .groups.flatMap { it.rows }.single()

  private fun working(change: (J3Thread) -> J3Thread = { it }) = change(thread("W", "/x/alpha", ThreadState.WORKING).copy(turnStartedAt = now - 180_000))
  private fun asking(question: Boolean = false) = thread("Q", "/x/alpha", ThreadState.WAITING).copy(turnStartedAt = now - 600_000, question = question)
  private fun doneThread(read: Boolean, change: (J3Thread) -> J3Thread = { it }) =
    change(thread("D", "/x/alpha", ThreadState.IDLE).copy(outcome = TurnOutcome.DONE, finishedAt = now - 120_000, readAt = if (read) now else 0))
  private fun answer(lead: String, code: String?) = j3.ui.details.NeedsYou("t1-p1", lead, code, "", "2m", "allow", "deny", revision = 3)

  @Test
  fun `a working row runs the whole command from ThreadNow`() {
    val command = "./gradlew :plugins:j3:test --tests j3.ui.ThreadsPanelStateTest --info --stacktrace"
    val row = rowOf(working(), doing = mapOf("W" to ThreadNow.Running(command, now - 60_000)))
    assertEquals(StateWord("Working", RowTone.Success, j3.ui.kit.DotState.Working), stateWord(row))
    // Not cut to its first two words as today's row: the row cuts it by its width.
    assertEquals(Line2("Running ", code = command), line2(row))
    assertEquals(ThreadNow.Running(command, now - 60_000), row.now)
    assertEquals("3m", row.time)
    assertFalse(oneLine(row))
  }

  @Test
  fun `a working row waiting for a check says so`() {
    assertEquals(Line2("Waiting for Codex check"), line2(rowOf(working(), doing = mapOf("W" to ThreadNow.ForCheck("Codex", now - 1_000)))))
  }

  @Test
  fun `a thread whose agent asked for a review says so while it runs, also when its own turn is over`() {
    val doing = mapOf("W" to ThreadNow.ForReview("Codex", 4, now - 1_000))
    assertEquals(Line2("Waits for the review of Codex"), line2(rowOf(working(), doing = doing)))
    val over = working().copy(state = ThreadState.IDLE, turnStartedAt = null, finishedAt = now, outcome = TurnOutcome.DONE, lastSaid = "I ask for a second opinion.")
    assertEquals(Line2("Waits for the review of Codex"), line2(rowOf(over, doing = doing)))
    assertEquals(Line2("The review of Codex waits for you"), line2(rowOf(over, doing = mapOf("W" to ThreadNow.ForReview("Codex", 4, now, waits = true)))))
    assertEquals(Line2("I ask for a second opinion."), line2(rowOf(over)))
  }

  @Test
  fun `a working row waiting for a resource names it, its holder and how long it is held`() {
    val row = rowOf(working(), doing = mapOf("W" to ThreadNow.ForResource("dev-app", "Fix paste", 180_000)))
    assertEquals(Line2("Waiting for ", code = "dev-app", tail = " · held by “Fix paste” · 3m"), line2(row))
    assertEquals(Line2("Waiting for ", code = "dev-app", tail = " · held by “Fix paste”"), line2OfNow(ThreadNow.ForResource("dev-app", "Fix paste", null), now))
    // The user's answer is said by the row of Needs you, not here.
    assertNull(line2OfNow(ThreadNow.ForUser(ThreadNow.Ask.APPROVAL, now), now))
    assertNull(line2OfNow(null, now))
  }

  @Test
  fun `a working row with subagents counts them first`() {
    val kids = working { it.copy(subagents = listOf(sub("k1", j3.threads.SubagentState.RUNNING), sub("k2", j3.threads.SubagentState.RUNNING))) }
    assertEquals(Line2("2 subagents · Running ", code = "make"), line2(rowOf(kids, doing = mapOf("W" to ThreadNow.Running("make", null)))))
    assertEquals(Line2("2 subagents"), line2(rowOf(kids)))
  }

  @Test
  fun `a working row with nothing to say says Thinking`() {
    assertEquals(Line2("Thinking"), line2(rowOf(working())))
  }

  @Test
  fun `an approval of a command and of a file say what they want in amber`() {
    val command = rowOf(asking(), waiting = mapOf("Q" to Waiting("Approval", "npm install", answer = answer("Run", "npm install @pay/sdk"), kind = "execute")))
    assertEquals(StateWord("Approval", RowTone.Warning, j3.ui.kit.DotState.Waiting), stateWord(command))
    assertEquals(Line2("Wants to run ", code = "npm install @pay/sdk", tone = RowTone.Warning), line2(command))
    val file = rowOf(asking(), waiting = mapOf("Q" to Waiting("Approval", "Edit feed.go", answer = answer("Edit feed.go", "internal/feed.go"), kind = "edit")))
    assertEquals(Line2("Edit feed.go ", code = "internal/feed.go", tone = RowTone.Warning), line2(file))
    // With no request shown whole, the short words of today.
    val short = rowOf(asking(), waiting = mapOf("Q" to Waiting("Approval", "gradlew test")))
    assertEquals(Line2("gradlew test", tone = RowTone.Warning), line2(short))
    assertFalse(oneLine(short))
    assertEquals(NEEDS_YOU_ID, threadsPanelState(listOf(asking()), nowMs = now).groups.single().id)
  }

  @Test
  fun `a plan`() {
    val row = rowOf(asking(), waiting = mapOf("Q" to Waiting("Plan", "plan ready for review")))
    assertEquals(StateWord("Plan", RowTone.Warning, j3.ui.kit.DotState.Waiting), stateWord(row))
    assertEquals(Line2("Plan ready for review", tone = RowTone.Warning), line2(row))
  }

  @Test
  fun `a question`() {
    val row = rowOf(asking(question = true), waiting = mapOf("Q" to Waiting("Question", "two columns, or one")))
    assertEquals(StateWord("Question", RowTone.Warning, j3.ui.kit.DotState.Waiting), stateWord(row))
    assertEquals(Line2("Asks: two columns, or one", tone = RowTone.Warning), line2(row))
  }

  @Test
  fun `a failed row`() {
    val row = rowOf(failed())
    assertEquals(StateWord("Failed", RowTone.Danger, j3.ui.kit.DotState.Failed), stateWord(row))
    assertEquals(Line2("Agent process exited (code 1)", tone = RowTone.Danger), line2(row))
    assertEquals("1m", row.time)
  }

  @Test
  fun `a reply whose work ended with its session says the time of the reply's end`() {
    // #79: such a reply wrote turnFinishedAt and no finishedAt.
    val row = rowOf(thread("A", "/x/alpha", ThreadState.IDLE).copy(outcome = TurnOutcome.DONE, finishedAt = null, turnFinishedAt = now - 60_000, readAt = 1))
    assertEquals("1m", row.time)
  }

  @Test
  fun `a limited row has no time`() {
    val row = rowOf(limited())
    assertEquals(StateWord("Limited", RowTone.Danger, j3.ui.kit.DotState.Failed), stateWord(row))
    assertEquals(Line2("Usage limit · resets in 1h 12m", tone = RowTone.Danger), line2(row))
    assertEquals("", row.time)
    assertEquals(Line2("Usage limit", tone = RowTone.Danger), line2(rowOf(limited(until = null))))
  }

  @Test
  fun `an unread done row says Started by, then lastSaid, then the branch`() {
    val starter = thread("S", "/x/alpha", ThreadState.IDLE).copy(title = "Fix the price feed")
    val said = "Added the button and 6 tests"
    val all = doneThread(read = false) { it.copy(startedBy = j3.threads.StartedBy("S", "Old"), branch = "j3/fix", worktreePath = "/w/1") }
    val started = rowOf(all, known = listOf(all, starter)).copy(lastSaid = said)
    assertTrue(started.unread)
    assertFalse(oneLine(started))
    assertEquals(Line2("Started by ", starter = StarterLink("Fix the price feed", "S")), line2(started))
    assertEquals(Line2(said), line2(rowOf(all.copy(startedBy = null)).copy(lastSaid = said)))
    assertEquals(Line2("j3/fix", branchIcon = true), line2(rowOf(all.copy(startedBy = null))))
    assertEquals(Line2("j3/fix"), line2(rowOf(all.copy(startedBy = null, worktreePath = null))))
    assertNull(line2(rowOf(all.copy(startedBy = null, branch = null, worktreePath = null))))
  }

  @Test
  fun `a read done row keeps its preview and project`() {
    val row = rowOf(doneThread(read = true) { it.copy(branch = "j3/fix") }).copy(lastSaid = "Added the button")
    assertFalse(row.unread)
    assertNull(stateWord(row))
    assertFalse(oneLine(row))
    assertEquals(Line2("Added the button"), line2(row))
    assertEquals(Line2("j3/fix"), line2(row.copy(lastSaid = null)))
    assertTrue("Added the button, alpha" in rowSaid(row), rowSaid(row))
  }

  @Test
  fun `only settled rows are compact`() {
    assertTrue(oneLine(rowOf(doneThread(read = true) { it.copy(state = ThreadState.SETTLED) })))
    assertFalse(oneLine(rowOf(doneThread(read = true) { it.copy(pinned = true) })))
    val reviewed = doneThread(read = true)
    val review = doneThread(read = true) { it.copy(id = "R", reviewOf = j3.review.ReviewOf("D", "Title D", "")) }
    val rows = threadsPanelState(listOf(reviewed, review), nowMs = now).groups.flatMap { it.rows }
    assertTrue(rows.none { oneLine(it) })
    assertTrue(rows.single { it.threadId == "R" }.reviews)
    // An unread one is two lines, and nothing that needs the user is ever one line.
    assertFalse(oneLine(rowOf(doneThread(read = false) { it.copy(pinned = true) })))
    assertFalse(oneLine(rowOf(failed())))
  }

  @Test
  fun `a draft`() {
    val draft = J3Thread("N", "New thread", "/x/alpha", "replay", null, ThreadState.IDLE, null, 0, 0)
    val row = rowOf(draft)
    assertEquals(RowKind.DRAFT, row.kind)
    assertNull(stateWord(row))
    assertEquals(Line2("not started"), line2(row))
    assertFalse(oneLine(row))
  }

  @Test
  fun `a found row`() {
    val state = threadsPanelState(listOf(working { it.copy(title = "Paste") }, doneThread(read = true)), nowMs = now)
    val hit = j3.palette.PaletteItem.MessageItem("D", "m1", "the words that were found", "Title D")
    val found = state.search("words", listOf(hit)).groups.single { it.id == MESSAGES_ID }.rows.single()
    assertEquals(RowKind.FOUND, found.kind)
    assertEquals(Line2("the words that were found"), line2(found))
    assertNull(stateWord(found))
    assertFalse(oneLine(found))
    val live = threadsPanelState(listOf(working()), nowMs = now).search("Nothing", listOf(j3.palette.PaletteItem.MessageItem("W", "m1", "snip", "Title W")))
    assertEquals(StateWord("Working", RowTone.Success, j3.ui.kit.DotState.Working), stateWord(live.groups.single().rows.single()))
  }

  @Test
  fun `no project`() = j3.withTempHome { home ->
    val scratch = doneThread(read = false) { it.copy(projectPath = home.resolve("workspace").toString(), branch = "b", worktreePath = "/w") }
    val row = rowOf(scratch, scratchIds = setOf("D"))
    assertEquals(NO_PROJECT, row.projectLabel)
    assertNull(row.projectMark)
    assertEquals("scratch folder", row.place)
    assertNull(row.branch)
    assertEquals(projectColor("alpha"), rowOf(doneThread(read = false)).projectMark)
  }

  @Test
  fun `a pinned row inside Pinned offers Unpin and says pinned, and a settled pinned row outside Pinned carries pinMark`() {
    val insideDone = rowOf(doneThread(read = true) { it.copy(pinned = true) })
    assertTrue(insideDone.pinned)
    assertFalse(insideDone.pinMark)
    assertEquals(listOf(HoverButton.Settle, HoverButton.Unpin, HoverButton.More), hoverButtons(insideDone))
    assertTrue(", pinned" in rowSaid(insideDone), rowSaid(insideDone))
    val insideWorking = rowOf(working { it.copy(pinned = true) })
    assertTrue(insideWorking.pinned)
    assertFalse(insideWorking.pinMark)
    assertEquals(RowKind.WORKING, insideWorking.kind)
    assertEquals(listOf(HoverButton.Unpin, HoverButton.More), hoverButtons(insideWorking))
    assertTrue(", pinned" in rowSaid(insideWorking), rowSaid(insideWorking))
    val settledOutside = rowOf(doneThread(read = true) { it.copy(state = ThreadState.SETTLED, pinned = true) })
    assertTrue(settledOutside.pinned)
    assertTrue(settledOutside.pinMark)
    assertTrue(", pinned" in rowSaid(settledOutside), rowSaid(settledOutside))
  }

  @Test
  fun `an unpinned row offers Pin`() {
    val row = rowOf(doneThread(read = true))
    assertEquals(listOf(HoverButton.Settle, HoverButton.Pin, HoverButton.More), hoverButtons(row))
    assertFalse(", pinned" in rowSaid(row), rowSaid(row))
  }

  @Test
  fun `every row with a starter offers Open starter, a gone starter none`() {
    val starter = thread("S", "/x/alpha", ThreadState.IDLE).copy(title = "Starter")
    val by = j3.threads.StartedBy("S", "Starter")
    for (t in listOf(doneThread(read = true), doneThread(read = false), working(), failed(), doneThread(read = true) { it.copy(state = ThreadState.SETTLED) })) {
      val row = rowOf(t.copy(startedBy = by), known = listOf(t, starter))
      assertTrue(HoverButton.OpenStarter in hoverButtons(row), "${t.id}: ${hoverButtons(row)}")
      assertEquals(HoverButton.More, hoverButtons(row).last())
      val gone = rowOf(t.copy(startedBy = by))
      assertEquals(StarterLink("Starter", null), gone.startedBy)
      assertFalse(HoverButton.OpenStarter in hoverButtons(gone), "${t.id}: ${hoverButtons(gone)}")
    }
  }

  @Test
  fun `hover buttons and their place by kind`() {
    val done = rowOf(doneThread(read = false))
    assertEquals(listOf(HoverButton.Settle, HoverButton.Pin, HoverButton.More), hoverButtons(done))
    assertEquals(HoverPlace.Line1, hoverPlace(done))
    for (row in listOf(rowOf(failed()), rowOf(limited()))) {
      assertEquals(listOf(HoverButton.Settle, HoverButton.Pin, HoverButton.More), hoverButtons(row))
      assertEquals(HoverPlace.Line2, hoverPlace(row))
    }
    for (row in listOf(rowOf(working()), rowOf(asking()), rowOf(asking(question = true)), rowOf(asking(), waiting = mapOf("Q" to Waiting("Plan", null))))) {
      assertEquals(listOf(HoverButton.Pin, HoverButton.More), hoverButtons(row))
      assertEquals(HoverPlace.Line2, hoverPlace(row))
    }
    val settled = rowOf(doneThread(read = true) { it.copy(state = ThreadState.SETTLED) })
    assertEquals(listOf(HoverButton.Reopen, HoverButton.More), hoverButtons(settled))
    assertEquals(HoverPlace.Line1, hoverPlace(settled))
  }

  @Test
  fun `the tip lines in order`() {
    val starter = thread("S", "/x/alpha", ThreadState.IDLE).copy(title = "Starter")
    val t = doneThread(read = true) {
      it.copy(
        state = ThreadState.SETTLED, modelId = "replay-slow", branch = "j3/fix", worktreePath = "/w/1", checkedBy = listOf("Codex"),
        talked = listOf(j3.threads.Talked("B", "Other thread")), pull = j3.pulls.PullRef(41, j3.pulls.PullState.MERGED, false, "https://x/41", 0),
        startedBy = j3.threads.StartedBy("S", "Starter"),
      )
    }
    val row = rowOf(t, known = listOf(t, starter), kept = mapOf("D" to "it has changes."))
    assertEquals(listOf(
      TipLine(TipKind.Agent, "Replay", "replay-slow", agentId = "replay"),
      TipLine(TipKind.Place, "j3/fix", "own worktree"),
      TipLine(TipKind.CheckedBy, "Checked by Codex", agentId = "codex"),
      TipLine(TipKind.Talked, "Talked to Other thread"),
      TipLine(TipKind.Pull, "Pull request #41 merged"),
      TipLine(TipKind.WorktreeKept, "Worktree kept: it has changes"),
      TipLine(TipKind.StartedBy, "Started by Starter"),
    ), tipLines(row))
    val review = rowOf(doneThread(read = true) { it.copy(reviewOf = j3.review.ReviewOf("X", "Gone", "")) })
    assertEquals(TipLine(TipKind.ReadOnly, "Read-only review"), tipLines(review).last())
    assertEquals(PrTone.Merged, row.prTone)
    assertEquals("#41", row.prNumber)
    // On line 2 of an unread done row, the starter is not said again on the card.
    val unread = rowOf(doneThread(read = false) { it.copy(startedBy = j3.threads.StartedBy("S", "Starter")) }, known = listOf(starter))
    assertEquals(listOf(TipKind.Agent, TipKind.Place), tipLines(unread).map { it.kind })
    assertEquals(TipLine(TipKind.Place, "project folder"), tipLines(unread)[1])
  }

  @Test
  fun `rowSaid`() {
    val t = doneThread(read = false) { it.copy(title = "Fix paste", label = "Blue", pinned = true, modelId = "m1") }
    val said = rowSaid(rowOf(t).copy(lastSaid = "Added the button"))
    assertEquals("Fix paste, Done, 2m, Added the button, alpha, unread, pinned, label Blue, Replay · m1, project folder", said)
    val live = rowOf(asking(), waiting = mapOf("Q" to Waiting("Approval", "gradlew test")))
    assertTrue(rowSaid(live).startsWith("Title Q, Approval, 10m, gradlew test, alpha, read"), rowSaid(live))
  }

  @Test
  fun `subagent words`() {
    val running = working { it.copy(turnStartedAt = 0, subagents = listOf(
      sub("k1", j3.threads.SubagentState.RUNNING, startedAt = now - 180_000), sub("k3", j3.threads.SubagentState.FAILED, startedAt = now - 120_000, endedAt = now - 60_000),
      sub("k4", j3.threads.SubagentState.WAITING),
    )) }
    assertEquals(listOf("Working" to "3m", "Failed" to "1m", "Needs you" to ""), rowOf(running).children.map { it.word to it.time })
  }

  @Test
  fun `the subagents of a row that does not work are on its card and said`() {
    val ran = rowOf(doneThread(read = true) { it.copy(subagentsRan = 3) })
    assertEquals(TipLine(TipKind.Subagents, "3 subagents ran"), tipLines(ran).single { it.kind == TipKind.Subagents })
    assertTrue("3 subagents ran" in rowSaid(ran), rowSaid(ran))
    // A working row says them on line 2, not again on its card.
    val kids = working { it.copy(subagents = listOf(sub("k1", j3.threads.SubagentState.RUNNING))) }
    assertTrue(tipLines(rowOf(kids)).none { it.kind == TipKind.Subagents })
  }

  @Test
  fun `a branch known to have no pull request says so on its card`() {
    val row = rowOf(doneThread(read = true) { it.copy(branch = "j3/fix", pullAsked = true) })
    assertEquals("no PR", row.pull)
    assertEquals(TipLine(TipKind.Pull, "No pull request"), tipLines(row).single { it.kind == TipKind.Pull })
    assertTrue("No pull request" in rowSaid(row), rowSaid(row))
  }

  @Test
  fun `a draft started by a thread says Started by on line 2`() {
    val starter = thread("S", "/x/alpha", ThreadState.IDLE).copy(title = "Starter")
    val draft = J3Thread("N", "New thread", "/x/alpha", "replay", null, ThreadState.IDLE, null, 0, 0, startedBy = j3.threads.StartedBy("S", "Starter"))
    assertEquals(Line2("Started by ", starter = StarterLink("Starter", "S")), line2(rowOf(draft, known = listOf(draft, starter))))
  }

  @Test
  fun `a command longer than a row looks at ends with an ellipsis`() {
    val code = line2(rowOf(working(), doing = mapOf("W" to ThreadNow.Running("x".repeat(5_000), null))))!!.code!!
    assertTrue(code.endsWith("…"), code.takeLast(5))
    assertTrue(code.length <= 4_001, code.length.toString())
    for (command in listOf(" " + "x".repeat(5_000), "x".repeat(4_000) + "   y")) {
      val cut = line2OfNow(ThreadNow.Running(command, null), now)!!.code!!
      assertTrue(cut.endsWith("…") && !cut.endsWith("……"), command.takeLast(5))
    }
    // Spaces at the end are no more of the command.
    assertEquals("x".repeat(4_000), line2OfNow(ThreadNow.Running("x".repeat(4_000) + "    ", null), now)!!.code)
  }

  @Test
  fun `Locate takes the filters off only when the built list has no row of the thread`() {
    val state = threadsPanelState(listOf(doneThread(read = true)), nowMs = now)
    assertFalse(locateTakesFiltersOff(state, "D"))
    assertTrue(locateTakesFiltersOff(state, "X"))
    // Before the first build the list has no rows at all: that says nothing about the filters.
    assertFalse(locateTakesFiltersOff(ThreadsPanelState(emptyList(), built = false), "X"))
  }

  // --- the needs-you reads (#47, Task 4) -------------------------------------------------------------------------------

  private val onceChoices = listOf(j3.agents.PermissionChoice("allow-once", "Allow", true), j3.agents.PermissionChoice("reject-once", "Deny", false))
  private fun waits(id: String = "A", question: Boolean = false) = thread(id, "/x/alpha", ThreadState.WAITING).copy(turnStartedAt = now - 600_000, question = question)
  private fun request(title: String, kind: String, paths: List<String> = emptyList(), startedAt: Long? = now - 120_000, revision: Int = 3, key: String = "1") = listOf(
    tool("t$key", title, kind).copy(paths = paths, startedAt = startedAt, command = title.takeIf { kind == "execute" }),
    ask("p$key", "t$key", "", kind).copy(choices = onceChoices, revision = revision, command = title.takeIf { kind == "execute" }),
  )

  @Test
  fun `a card line puts its quiet words where frame 3 draws them`() {
    assertEquals(TipParts("Checked by", "Codex", ""), tipParts(TipLine(TipKind.CheckedBy, "Checked by Codex", agentId = "codex")))
    assertEquals(TipParts("Talked to", "Cart totals with tax", ""), tipParts(TipLine(TipKind.Talked, "Talked to Cart totals with tax")))
    assertEquals(TipParts("", "Claude Code", "· Opus 5.5"), tipParts(TipLine(TipKind.Agent, "Claude Code", "Opus 5.5", agentId = "claude")))
    assertEquals(TipParts("", "c/audit-images", "· own worktree"), tipParts(TipLine(TipKind.Place, "c/audit-images", "own worktree")))
    assertEquals(TipParts("", "scratch folder", ""), tipParts(TipLine(TipKind.Place, "scratch folder")))
    assertEquals(TipParts("", "Read-only review", ""), tipParts(TipLine(TipKind.ReadOnly, "Read-only review")))
  }

  @Test
  fun `a request whose call is called Run says its command once`() {
    // Replay's request: a call called "Run echo hello" that runs `echo hello`.
    fun named(command: String?) = request("Run echo hello", "execute").map {
      when (it) {
        is j3.threads.TranscriptItem.Permission -> it.copy(command = command)
        is j3.threads.TranscriptItem.ToolCall -> it.copy(command = command)
        else -> it
      }
    }
    val wait = waitingOf(waits(), named("echo hello"), now)!!
    assertEquals(Line2("Wants to run ", code = "echo hello", tone = RowTone.Warning), line2(rowOf(waits(), waiting = mapOf("A" to wait))))
    // No command named: the request's words as they are, not after a second verb, and still answered in the row.
    val words = waitingOf(waits(), named(null), now)!!
    val row = rowOf(waits(), waiting = mapOf("A" to words), selected = "A")
    assertEquals(Line2("Run echo hello", tone = RowTone.Warning), line2(row))
    assertTrue(answerOffered(row))
    // The tooltip of Approve once names what is approved: the command, else the words.
    assertEquals("Approve once: Run echo hello", approveOnceTip(line2(row)!!))
    assertEquals("Approve once: echo hello", approveOnceTip(Line2("Wants to run ", code = "echo hello")))
    // A command j3 did not keep: the words, and no answer in the row.
    val unknown = rowOf(waits(), waiting = mapOf("A" to waitingOf(waits(), named(""), now)!!), selected = "A")
    assertEquals(Line2("Run echo hello", tone = RowTone.Warning), line2(unknown))
    assertFalse(answerOffered(unknown))
  }

  @Test
  fun `one approval shown whole gives an answer with allow, deny and its revision`() {
    val wait = waitingOf(waits(), request("npm install @pay/sdk", "execute"), now)!!
    assertEquals("Approval", wait.chip)
    assertEquals(Triple("allow-once", "reject-once", 3), wait.answer!!.let { Triple(it.allowId, it.denyId, it.revision) })
    assertEquals("npm install @pay/sdk", wait.answer!!.code)
    assertEquals("execute", wait.kind)
    assertFalse(wait.unreadable)
    val row = rowOf(waits(), waiting = mapOf("A" to wait))
    assertEquals(Line2("Wants to run ", code = "npm install @pay/sdk", tone = RowTone.Warning), line2(row))
    assertEquals(wait.answer, row.answer)
  }

  @Test
  fun `a file request shown whole gives an answer with its words and path`() {
    val wait = waitingOf(waits(), request("Edit feed.go", "edit", paths = listOf("/x/alpha/internal/feed.go")), now)!!
    assertEquals(listOf("Edit feed.go", "internal/feed.go", "allow-once"), wait.answer!!.let { listOf(it.lead, it.code, it.allowId) })
    assertEquals(Line2("Edit feed.go ", code = "internal/feed.go", tone = RowTone.Warning), line2(rowOf(waits(), waiting = mapOf("A" to wait))))
  }

  @Test
  fun `two requests, a mismatch, a move, a plan and a question give no answer`() {
    val two = request("ls", "execute", key = "1") + request("pwd", "execute", key = "2")
    val mismatch = request("ls", "execute").let { listOf(it[0], (it[1] as j3.threads.TranscriptItem.Permission).copy(kindMismatch = true)) }
    val move = request("Move feed.go", "move", paths = listOf("/x/alpha/feed.go"))
    val plan = request("Ready to code?", "switch_mode")
    for ((name, items) in listOf("two" to two, "mismatch" to mismatch, "move" to move, "plan" to plan)) {
      val wait = waitingOf(waits(), items, now)!!
      assertNull(wait.answer, name)
      assertFalse(wait.unreadable, name)
    }
    val question = waitingOf(waits(question = true), listOf(j3.threads.TranscriptItem.Question("q1", "Which port?", emptyList())), now)!!
    assertNull(question.answer)
    assertEquals("Question", question.chip)
    // A move says its short words, and no path to answer.
    assertEquals(Line2("Move feed.go", tone = RowTone.Warning), line2(rowOf(waits(), waiting = mapOf("A" to waitingOf(waits(), move, now)!!))))
  }

  @Test
  fun `an unreadable transcript keeps Approval, says it cannot be read and gives no answer`() {
    val wait = waitingOf(waits(), null, now)!!
    assertEquals(Waiting("Approval", null, since = now - 600_000, unreadable = true), wait)
    val row = rowOf(waits(), waiting = mapOf("A" to wait))
    assertEquals(StateWord("Approval", RowTone.Warning, j3.ui.kit.DotState.Waiting), stateWord(row))
    assertEquals(Line2("Open the thread to see the request", tone = RowTone.Warning), line2(row))
    assertTrue(row.unreadable)
    assertNull(row.answer)
    assertEquals("Question", waitingOf(waits(question = true), null, now)!!.chip)
    assertNull(waitingOf(thread("B", "/x/alpha", ThreadState.WORKING), null, now))
  }

  @Test
  fun `the wait of a request is from its tool call's start`() {
    val asked = waitingOf(waits(), request("ls", "execute", startedAt = now - 120_000), now)!!
    assertEquals(now - 120_000, asked.since)
    assertEquals("2m", rowOf(waits(), waiting = mapOf("A" to asked)).time)
    // A call that does not say when it began: the turn's start.
    val unknown = waitingOf(waits(), request("ls", "execute", startedAt = null), now)!!
    assertEquals(now - 600_000, unknown.since)
    assertEquals("10m", rowOf(waits(), waiting = mapOf("A" to unknown)).time)
  }

  @Test
  fun `Needs you is ordered by kind, the longest wait first`() {
    fun w(chip: String, ago: Long) = Waiting(chip, null, since = now - ago)
    val threads = listOf(
      limited().copy(id = "L"), failed("F1").copy(finishedAt = now - 60_000), failed("F2").copy(finishedAt = now - 600_000),
      waits("Q", question = true), waits("P"), waits("A1"), waits("A2"), waits("A3"),
    )
    val waiting = mapOf("Q" to w("Question", 60_000), "P" to w("Plan", 30_000), "A1" to w("Approval", 60_000), "A2" to w("Approval", 300_000), "A3" to Waiting("Approval", null))
    val state = threadsPanelState(threads, nowMs = now, waiting = waiting)
    val rows = state.groups.single { it.id == NEEDS_YOU_ID }.rows
    assertEquals(listOf("A2", "A1", "A3", "P", "Q", "F2", "F1", "L"), rows.map { it.threadId })
    assertEquals(listOf(0, 0, 0, 1, 2, 3, 3, 4), rows.map(::needsYouRank))
    assertEquals("A2", state.needsYouId)
  }

  @Test
  fun `a thread in scratchIds is No project and Scratch`() {
    val t = doneThread(read = false) { it.copy(projectPath = "/x/somewhere", branch = "b", worktreePath = "/w") }
    val row = threadsPanelState(listOf(t), nowMs = now, scratchIds = setOf("D")).groups.single().rows.single()
    assertEquals(listOf(NO_PROJECT, null, "scratch folder", null), listOf(row.projectLabel, row.projectMark, row.place, row.branch))
    val grouped = threadsPanelState(listOf(t, thread("B", "/x/alpha", ThreadState.IDLE)), nowMs = now, scratchIds = setOf("D"), byProject = true)
    assertEquals(listOf("alpha", "Scratch"), grouped.groups.map { it.title })
    // Without the id, the same folder is a project of its own: the builder asks no file.
    assertEquals("somewhere", threadsPanelState(listOf(t), nowMs = now).groups.single().rows.single().projectLabel)
  }

  @Test
  fun `a review in Needs you keeps the order of kind and wait, and the bottom bar leads to the first row drawn`() {
    val parent = failed("F")
    val review = waits("R", question = true).copy(reviewOf = j3.review.ReviewOf("F", "Title F", ""))
    val state = threadsPanelState(listOf(parent, review), nowMs = now, waiting = mapOf("R" to Waiting("Question", null, since = now - 60_000)))
    val rows = state.groups.single { it.id == NEEDS_YOU_ID }.rows
    assertEquals(listOf("R", "F"), rows.map { it.threadId })
    assertEquals(rows.first().threadId, state.needsYouId)
  }

  @Test
  fun `the row offers an answer only on a selected approval with an allow choice that can be read, and it fits in three lines whole`() {
    val ask = j3.ui.details.NeedsYou("t1-c1", "Run", "npm install", "", "2m", allowId = "allow", denyId = "deny", revision = 3)
    val row = ThreadRow("pay", "Move checkout", "", ThreadStatus.APPROVAL, "2m", kind = RowKind.NEEDS_YOU, chip = "Approval", selected = true,
      wait = Waiting("Approval", "npm install", answer = ask, kind = "execute"))
    assertTrue(answerOffered(row))
    assertEquals(false, answerOffered(row.copy(selected = false)))
    assertEquals(false, answerOffered(row.copy(wait = row.wait!!.copy(answer = ask.copy(allowId = null)))))
    assertEquals(false, answerOffered(row.copy(wait = row.wait!!.copy(unreadable = true))))
    assertEquals(false, answerOffered(row.copy(status = ThreadStatus.QUESTION, chip = "Question")))
    assertEquals(false, answerOffered(row.copy(wait = row.wait!!.copy(chip = "Plan"), chip = "Plan")))
    assertEquals(Pressed("pay", "t1-c1", 3), pressedOf(row))
    assertTrue(answerFits(lines = 3, overflow = false))
    assertEquals(false, answerFits(lines = 4, overflow = false))
    assertEquals(false, answerFits(lines = 3, overflow = true))
    // Asked, not answered here: a selected approval, plan or question says so; one that cannot be read says its own line.
    assertTrue(answerAsked(row))
    assertTrue(answerAsked(row.copy(status = ThreadStatus.QUESTION, chip = "Question")))
    assertEquals(false, answerAsked(row.copy(selected = false)))
    assertEquals(false, answerAsked(row.copy(wait = row.wait!!.copy(unreadable = true))))
    assertEquals(false, answerAsked(row.copy(status = ThreadStatus.FAILED, chip = "Failed")))
  }

  @Test
  fun `Codex on 1a7021f - every request pressed stays pressed, whatever is answered after it`() {
    val a = Pressed("a", "t1-c1", 1)
    val b = Pressed("b", "t1-c1", 1)
    val once = pressOnce(emptySet(), a)!!
    val twice = pressOnce(once, b)!!
    assertEquals(null, pressOnce(twice, a), "a again after b does nothing")
    assertEquals(setOf(a, b, Pressed("a", "t1-c1", 2)), pressOnce(twice, Pressed("a", "t1-c1", 2)))
  }

  @Test
  fun `Codex on the whole of 47 - a running command is shown with what looks like a secret taken out`() {
    for (command in listOf("curl -H 'Authorization: Bearer abc123secret' https://example.invalid", "API_TOKEN=abc123secret make deploy", "npm test --token abc123secret")) {
      val shown = line2OfNow(ThreadNow.Running(command, now), now)!!.code!!
      assertFalse("abc123secret" in shown, shown)
    }
    assertEquals("make test", line2OfNow(ThreadNow.Running("make test", now), now)!!.code)
    // Address credentials cut by the first 4,000 characters: the word that is cut is not shown.
    val long = "x".repeat(3_975) + " https://user:sekretpassword12@example.invalid/a"
    assertFalse("sekret" in line2OfNow(ThreadNow.Running(long, now), now)!!.code!!)
  }
}
