package j3.usage

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TurnOutcome
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneOffset

class ContinueAtResetTest {
  private val now = 1_800_000_000L
  private val reset = now + 72 * 60

  /** A thread whose last turn the five-hour limit ended, as the session leaves it. */
  private fun limited(until: Long? = reset, kind: String? = "five_hour") = J3Thread(
    "A", "Title", "/x/alpha", "claude", null, ThreadState.IDLE, "s", 0, updatedAt = 500, outcome = TurnOutcome.LIMITED, finishedAt = 400,
    limitedUntil = until, usage = ThreadUsage(10, 100, limits = listOf(UsageLimit(kind, "rejected", 100.0, until), UsageLimit("seven_day", "allowed", 40.0, now + 9_000))),
  )

  /** The same after the user pressed "Continue at reset". */
  private fun asked(thread: J3Thread = limited()) = thread.copy(continueAt = thread.limitedUntil, continueAskedAt = thread.updatedAt)

  @Test
  fun `the banner names the agent, the limit and when it resets`() {
    assertEquals(LimitBanner("Claude's 5-hour limit is reached · resets in 1h 12m", canContinueAtReset = true, scheduled = false), limitBanner(limited(), "Claude", now))
    assertEquals("Claude's weekly limit is reached · resets in 1m", limitBanner(limited(now + 30, "seven_day"), "Claude", now)!!.text)
    // A limit the agent gave no name or no reset for is still said, without what is not known.
    assertEquals("Codex's usage limit is reached · resets in 1h 12m", limitBanner(limited(kind = null), "Codex", now)!!.text)
    assertEquals(LimitBanner("Claude's 5-hour limit is reached", canContinueAtReset = false, scheduled = false), limitBanner(limited(until = null), "Claude", now))
    assertEquals("Claude's usage limit is reached", limitBanner(limited(until = null).copy(usage = null), "Claude", now)!!.text)
    assertEquals(LimitBanner("Claude's 5-hour limit is reached · resets in 1h 12m", canContinueAtReset = true, scheduled = true), limitBanner(asked(), "Claude", now))
  }

  @Test
  fun `there is no banner for a thread that is not limited, whose limit has reset, or whose note was closed`() {
    assertNull(limitBanner(limited().copy(outcome = TurnOutcome.FAILED), "Claude", now))
    assertNull(limitBanner(limited().copy(outcome = null, state = ThreadState.WORKING), "Claude", now))
    assertNull(limitBanner(limited().copy(state = ThreadState.SETTLED), "Claude", now))
    assertNull(limitBanner(limited(), "Claude", reset))
    assertNull(limitBanner(limited().copy(limitDismissed = true), "Claude", now))
    // A high or rejected limit on the thread's usage alone is not this thread's: its own turn must have ended by it.
    assertNull(limitBanner(limited().copy(outcome = TurnOutcome.DONE, limitedUntil = null), "Claude", now))
  }

  @Test
  fun `the label says at what time of day the thread goes on`() {
    assertEquals("Will continue at 14:30", continueLabel(limited().copy(continueAt = 52_200), ZoneOffset.UTC))
    assertEquals("Will continue at 16:30", continueLabel(limited().copy(continueAt = 52_200), ZoneOffset.ofHours(2)))
    assertNull(continueLabel(limited(), ZoneOffset.UTC))
  }

  @Test
  fun `a thread nobody asked to continue is left alone`() {
    assertEquals(ContinueStep.None, continueStep(limited(), now))
    assertEquals(ContinueStep.None, continueStep(limited(), reset + 5))
  }

  @Test
  fun `before the reset it waits, and from the reset on it sends, however late`() {
    assertEquals(ContinueStep.Wait(reset), continueStep(asked(), now))
    assertEquals(ContinueStep.Wait(reset), continueStep(asked(), reset - 1))
    assertEquals(ContinueStep.Send, continueStep(asked(), reset))
    // The machine slept through the reset and woke hours later.
    assertEquals(ContinueStep.Send, continueStep(asked(), reset + 9 * 3600))
  }

  @Test
  fun `the request is forgotten when the user acted first or the thread is no longer limited and idle`() {
    for (late in listOf(now, reset + 60)) {
      assertEquals(ContinueStep.Forget, continueStep(asked().copy(state = ThreadState.WORKING), late))
      assertEquals(ContinueStep.Forget, continueStep(asked().copy(state = ThreadState.WAITING), late))
      assertEquals(ContinueStep.Forget, continueStep(asked().copy(state = ThreadState.SETTLED), late))
      assertEquals(ContinueStep.Forget, continueStep(asked().copy(outcome = TurnOutcome.DONE), late))
      assertEquals(ContinueStep.Forget, continueStep(asked().copy(outcome = TurnOutcome.STOPPED), late))
      // Anything that changed the thread after the button was pressed: a message, a rename, another agent or mode.
      assertEquals(ContinueStep.Forget, continueStep(asked().copy(updatedAt = 501), late))
      // A request without the moment it was made cannot be told from one the user overtook.
      assertEquals(ContinueStep.Forget, continueStep(asked().copy(continueAskedAt = null), late))
    }
  }

  private class Fixture(val store: ThreadStore, val id: String) {
    var time = 0L
    val sent = ArrayList<String>()
    var busy = false
    /** What the user does in the moment between the decision to send and the sending. */
    var meanwhile: () -> Unit = {}
    /** What happens right after the turn started, before the sending returns: the session runs the turn on its own. */
    var afterStart: () -> Unit = {}
    /** Set: the sending only queues the turn, as the session does; its look at the thread comes later, by [start]. */
    var queued = false
    private var look: (() -> Boolean)? = null
    private var drop: (() -> Unit)? = null
    /** Every drop callback handed over, in order. */
    val drops = ArrayList<() -> Unit>()
    /** The thread's project was taken out of j3. */
    var hidden = false
    val scheduler = ContinueAtReset(store, { time }, hidden = { hidden }) { threadId, asFound, dropped ->
      meanwhile()
      if (busy) return@ContinueAtReset false
      // As the session does it: the thread is looked at once more in the step that starts the turn.
      val starts = { if (!asFound(store.get(threadId)!!)) false else { sent += threadId; afterStart(); true } }
      if (queued) { look = starts; drop = dropped; drops += dropped; true } else starts()
    }
    /** The queued turn is dropped before its look at the thread: removed from the queue, or failed before it. */
    fun dropQueued() { drop!!.invoke(); look = null; drop = null }
    /** The queued turn reaches the step that starts it. */
    fun start(): Boolean = look!!.invoke().also { look = null }
    fun thread() = store.get(id)!!
  }

  private fun fixture(): Fixture {
    val store = ThreadStore()
    val id = store.create("/x/alpha", "replay", null, "T").id
    store.update(id) { it.copy(outcome = TurnOutcome.LIMITED, finishedAt = 400, limitedUntil = reset) }
    return Fixture(store, id).also { it.time = now }
  }

  @Test
  fun `the wish to continue is kept beside the thread without counting as a change to it, and survives a restart`() = withTempHome {
    val f = fixture()
    val before = f.thread().updatedAt
    f.store.setContinueAt(f.id, reset)
    assertEquals(listOf(reset, before, before), f.thread().let { listOf(it.continueAt, it.continueAskedAt, it.updatedAt) })
    assertEquals(f.thread(), ThreadStore().get(f.id))
    f.store.setContinueAt(f.id, null)
    assertEquals(listOf(null, null, before), f.thread().let { listOf(it.continueAt, it.continueAskedAt, it.updatedAt) })
    assertEquals(f.thread(), ThreadStore().get(f.id))
  }

  @Test
  fun `continue is sent once when the reset has passed, also when the machine woke up late`() = withTempHome {
    val f = fixture()
    f.store.setContinueAt(f.id, reset)
    f.scheduler.tick()
    f.time = reset - 1
    f.scheduler.tick()
    assertEquals(emptyList<String>(), f.sent)
    assertEquals(reset, f.thread().continueAt)
    // Nothing looked at the clock for hours: the first look after that sends, and the looks after it do not.
    f.time = reset + 5 * 3600
    f.scheduler.tick()
    assertEquals(listOf(f.id), f.sent)
    assertEquals(null to null, f.thread().let { it.continueAt to it.continueAskedAt })
    f.scheduler.tick()
    f.time += 30
    f.scheduler.tick()
    assertEquals(listOf(f.id), f.sent)
    // Gone from the disk too: a restart does not send it again.
    assertNull(ThreadStore().get(f.id)!!.continueAt)
  }

  @Test
  fun `a clock set back after the reset passed changes nothing that was sent, and one set forward sends once`() = withTempHome {
    val f = fixture()
    f.store.setContinueAt(f.id, reset)
    f.time = reset + 1
    f.scheduler.tick()
    f.time = now
    f.scheduler.tick()
    f.time = reset + 100
    f.scheduler.tick()
    assertEquals(listOf(f.id), f.sent)
  }

  @Test
  fun `nothing is sent when the user acted first, and the request is dropped for good`() = withTempHome {
    val f = fixture()
    f.store.setContinueAt(f.id, reset)
    // The user sent a message of their own, renamed the thread, picked another mode: any change after the button.
    f.store.update(f.id) { it.copy(title = "Renamed") }
    f.scheduler.tick()
    assertNull(f.thread().continueAt)
    f.time = reset + 1
    f.scheduler.tick()
    assertEquals(emptyList<String>(), f.sent)
  }

  @Test
  fun `nothing is sent into a settled or deleted thread, or one whose limit note was replaced by another turn`() = withTempHome {
    val settled = fixture()
    settled.store.setContinueAt(settled.id, reset)
    settled.store.update(settled.id) { it.copy(state = ThreadState.SETTLED) }
    val deleted = fixture()
    deleted.store.setContinueAt(deleted.id, reset)
    deleted.store.delete(deleted.id)
    for (f in listOf(settled, deleted)) {
      f.time = reset + 1
      f.scheduler.tick()
      assertEquals(emptyList<String>(), f.sent)
    }
    assertNull(settled.thread().continueAt)
  }

  @Test
  fun `the user acting in the very moment between the decision and the sending still comes first`() = withTempHome {
    for (act in listOf<(ThreadStore, String) -> Unit>(
      { store, id -> store.update(id) { it.copy(state = ThreadState.SETTLED) } },
      { store, id -> store.update(id) { it.copy(title = "Renamed") } },
      { store, id -> store.update(id) { it.copy(outcome = TurnOutcome.DONE) } },
    )) {
      val f = fixture()
      f.store.setContinueAt(f.id, reset)
      f.time = reset
      f.meanwhile = { act(f.store, f.id) }
      f.scheduler.tick()
      f.meanwhile = {}
      f.scheduler.tick()
      assertEquals(emptyList<String>(), f.sent)
      assertNull(f.thread().continueAt)
    }
  }

  @Test
  fun `a wish asked of a thread as the user saw it is not saved when the thread changed before it could be`() = withTempHome {
    val f = fixture()
    val seen = f.thread().updatedAt
    // The button was pressed, and before the wish is written the user renames the thread.
    f.store.update(f.id) { it.copy(title = "Renamed") }
    f.store.setContinueAt(f.id, reset, seenUpdatedAt = seen)
    assertNull(f.thread().continueAt)
    f.store.setContinueAt(f.id, reset, seenUpdatedAt = f.thread().updatedAt)
    assertEquals(reset, f.thread().continueAt)
  }

  @Test
  fun `a thread is as found only while it is idle, limited and unchanged since the wish`() {
    assertEquals(true, asFound(asked(), 500))
    assertEquals(false, asFound(asked().copy(updatedAt = 501), 500))
    assertEquals(false, asFound(asked().copy(state = ThreadState.SETTLED), 500))
    assertEquals(false, asFound(asked().copy(state = ThreadState.WORKING), 500))
    assertEquals(false, asFound(asked().copy(outcome = TurnOutcome.FAILED), 500))
    assertEquals(false, asFound(asked(), null))
  }

  @Test
  fun `a thread that turns out to be busy at that moment gets nothing, then or later`() = withTempHome {
    val f = fixture()
    f.store.setContinueAt(f.id, reset)
    f.time = reset
    f.busy = true
    f.scheduler.tick()
    f.busy = false
    f.scheduler.tick()
    assertEquals(emptyList<String>(), f.sent)
    assertNull(f.thread().continueAt)
  }

  @Test
  fun `a thread file written before limits were known loads, with nothing about them`() = withTempHome { home ->
    val dir = java.nio.file.Files.createDirectories(home.resolve("threads").resolve("00000000-0000-4000-8000-000000000001"))
    java.nio.file.Files.writeString(dir.resolve("thread.json"),
      """{"id":"00000000-0000-4000-8000-000000000001","title":"Old","projectPath":"/x","agentId":"claude","modelId":null,"state":"IDLE","sessionId":"s","createdAt":1,"updatedAt":2,"outcome":"FAILED","finishedAt":2}""")
    val thread = ThreadStore().get("00000000-0000-4000-8000-000000000001")!!
    assertEquals(listOf(TurnOutcome.FAILED, null, null, null, false), thread.let { listOf(it.outcome, it.limitedUntil, it.continueAt, it.continueAskedAt, it.limitDismissed) })
    assertEquals(ContinueStep.None, continueStep(thread, now))
    assertNull(limitBanner(thread, "Claude", now))
  }

  @Test
  fun `a limit continues at its reset only with Resume at reset chosen and a reset that is known`() {
    assertEquals(reset, continueOnLimit(j3.settings.OnLimit.RESUME_AT_RESET, reset))
    assertNull(continueOnLimit(j3.settings.OnLimit.RESUME_AT_RESET, null))
    assertNull(continueOnLimit(j3.settings.OnLimit.PAUSE, reset))
    assertNull(continueOnLimit(j3.settings.OnLimit.PAUSE, null))
  }

  @Test
  fun `Codex on 96f0243ec7 - the wish is noted against the limit as it was written, so a Dismiss or an edit after it comes first`() = withTempHome {
    val store = ThreadStore()
    val dismissed = store.create("/x/alpha", "replay", null, "T").id
    val written = store.update(dismissed) { it.copy(outcome = TurnOutcome.LIMITED, finishedAt = 400, limitedUntil = reset) }
    store.update(dismissed) { it.copy(limitDismissed = true, continueAt = null, continueAskedAt = null) }
    noteOnLimit(store, written, j3.settings.OnLimit.RESUME_AT_RESET)
    assertNull(store.get(dismissed)!!.continueAt)
    val renamed = store.create("/x/alpha", "replay", null, "T").id
    val limited = store.update(renamed) { it.copy(outcome = TurnOutcome.LIMITED, finishedAt = 400, limitedUntil = reset) }
    store.update(renamed) { it.copy(title = "Renamed") }
    noteOnLimit(store, limited, j3.settings.OnLimit.RESUME_AT_RESET)
    assertNull(store.get(renamed)!!.continueAt)
    // Untouched since the limit: noted as the button notes it.
    val plain = store.create("/x/alpha", "replay", null, "T").id
    val alone = store.update(plain) { it.copy(outcome = TurnOutcome.LIMITED, finishedAt = 400, limitedUntil = reset) }
    noteOnLimit(store, alone, j3.settings.OnLimit.RESUME_AT_RESET)
    assertEquals(reset to alone.updatedAt, store.get(plain)!!.let { it.continueAt to it.continueAskedAt })
    noteOnLimit(store, alone, j3.settings.OnLimit.PAUSE)
    assertEquals(reset, store.get(plain)!!.continueAt)
  }

  @Test
  fun `Codex on bc023e1785 - Cancel pressed between the decision and the sending still comes first`() = withTempHome {
    val f = fixture()
    f.store.setContinueAt(f.id, reset)
    f.time = reset
    f.meanwhile = { f.store.cancelContinue(f.id) }
    f.scheduler.tick()
    assertEquals(emptyList<String>(), f.sent)
    // Cancel with a wish still on the thread takes it off without counting as a change to the thread.
    val g = fixture()
    g.store.setContinueAt(g.id, reset)
    val before = g.thread().updatedAt
    g.store.cancelContinue(g.id)
    assertEquals(listOf(null, null, before), g.thread().let { listOf(it.continueAt, it.continueAskedAt, it.updatedAt) })
  }

  @Test
  fun `X1 - a Cancel with no wish on the thread and none on its way changes nothing`() = withTempHome {
    val f = fixture()
    val before = f.thread()
    f.store.withdrawContinue(f.id)
    f.store.cancelContinue(f.id)
    assertEquals(before, f.thread())
    // A wish the scheduler took and that is still on its way: the Cancel counts as the user's act on the thread.
    val g = fixture()
    g.store.setContinueAt(g.id, reset)
    val asked = g.thread().updatedAt
    g.time = reset
    g.meanwhile = { g.store.cancelContinue(g.id) }
    g.scheduler.tick()
    assertEquals(emptyList<String>(), g.sent)
    assertTrue(g.thread().updatedAt > asked)
  }

  @Test
  fun `Codex on 4085aa85d6 - a continue that was sent leaves nothing on its way, so a later Cancel with no wish writes nothing`() = withTempHome {
    val f = fixture()
    f.store.setContinueAt(f.id, reset)
    f.time = reset
    f.scheduler.tick()
    assertEquals(listOf(f.id), f.sent)
    val before = f.thread()
    f.store.withdrawContinue(f.id)
    f.store.cancelContinue(f.id)
    assertEquals(before, f.thread())
  }

  @Test
  fun `Codex round 2 - a continue is on its way until its turn starts, not until it was handed over`() = withTempHome {
    val f = fixture()
    f.store.setContinueAt(f.id, reset)
    val asked = f.thread().updatedAt
    f.time = reset
    f.queued = true
    f.scheduler.tick()
    // Handed to the session; its turn has not started yet. A Cancel now counts as the user's act on the thread.
    f.store.withdrawContinue(f.id)
    f.store.cancelContinue(f.id)
    assertTrue(f.thread().updatedAt > asked)
    assertEquals(false, f.start())
    assertEquals(emptyList<String>(), f.sent)
  }

  @Test
  fun `Codex round 3 - a continue dropped before its turn's look is no longer on its way`() = withTempHome {
    val f = fixture()
    f.store.setContinueAt(f.id, reset)
    f.time = reset
    f.queued = true
    f.scheduler.tick()
    f.dropQueued()
    // A later limit, and a Cancel on its note with no wish on it: nothing is written.
    f.store.update(f.id) { it.copy(limitedUntil = reset + 3600) }
    val before = f.thread()
    f.store.withdrawContinue(f.id)
    f.store.cancelContinue(f.id)
    assertEquals(before, f.thread())
  }

  @Test
  fun `Codex on a3bde1b1df - a late drop of an earlier continue does not let go of a later one`() = withTempHome {
    val f = fixture()
    f.store.setContinueAt(f.id, reset)
    f.time = reset
    f.queued = true
    f.scheduler.tick()
    // A second wish, taken too, while the first one's drop is still on its way to the scheduler.
    f.store.setContinueAt(f.id, reset)
    val asked = f.thread().updatedAt
    f.scheduler.tick()
    assertEquals(2, f.drops.size)
    f.drops[0]()
    // The second is still on its way: a Cancel counts as the user's act on the thread.
    f.store.withdrawContinue(f.id)
    f.store.cancelContinue(f.id)
    assertTrue(f.thread().updatedAt > asked)
  }

  @Test
  fun `Codex on 93dab6449a - a Cancel written late, after a later limit's continue was taken, leaves that one alone`() = withTempHome {
    val f = fixture()
    f.store.setContinueAt(f.id, reset)
    // Cancel pressed on limit A; its write waits.
    val pressedOn = f.store.withdrawContinue(f.id)
    // Meanwhile a turn ran and limit B ended it; its wish is noted, comes due and is taken.
    f.store.update(f.id) { it.copy(outcome = TurnOutcome.LIMITED, limitedUntil = reset + 3600) }
    f.store.setContinueAt(f.id, reset + 3600)
    f.time = reset + 3600
    f.queued = true
    f.scheduler.tick()
    val before = f.thread()
    // The Cancel of A is written now: it was not pressed on B.
    f.store.cancelContinue(f.id, pressedOn)
    assertEquals(before, f.thread())
    assertEquals(true, f.start())
    assertEquals(listOf(f.id), f.sent)
  }

  @Test
  fun `Codex on cd31193248 - a Cancel written late leaves a later limit's wish alone, also after a new press of Continue`() = withTempHome {
    val f = fixture()
    f.store.setContinueAt(f.id, reset)
    val pressedOn = f.store.withdrawContinue(f.id)
    // Limit B, and Continue pressed on it (which lets go of the withdrawal), written before the Cancel of A.
    f.store.update(f.id) { it.copy(limitedUntil = reset + 3600) }
    f.store.allowContinue(f.id)
    f.store.setContinueAt(f.id, reset + 3600)
    val before = f.thread()
    f.store.cancelContinue(f.id, pressedOn)
    assertEquals(before, f.thread())
  }

  @Test
  fun `a Cancel written after the thread changed still takes off the wish it was pressed on`() = withTempHome {
    val f = fixture()
    f.store.setContinueAt(f.id, reset)
    val pressedOn = f.store.withdrawContinue(f.id)
    // The turn that hit the limit is still finishing: the thread changes once more before the Cancel is written.
    f.store.update(f.id) { it.copy(finishedAt = 401) }
    f.store.cancelContinue(f.id, pressedOn)
    assertNull(f.thread().continueAt)
    assertNull(f.thread().continueAskedAt)
  }

  @Test
  fun `Codex on 93dab6449a - a deleted thread leaves nothing behind about a continue`() = withTempHome {
    val f = fixture()
    f.store.setContinueAt(f.id, reset)
    f.time = reset
    f.queued = true
    f.scheduler.tick()
    f.store.withdrawContinue(f.id)
    assertTrue(f.store.continueTaken(f.id) != null)
    f.store.delete(f.id)
    assertNull(f.store.continueTaken(f.id))
    assertEquals(false, f.store.continueWithdrawn(f.id, 0))
  }

  @Test
  fun `Codex round 2 - once the turn started, a Cancel on a later limit before the sending returned writes nothing`() = withTempHome {
    val f = fixture()
    f.store.setContinueAt(f.id, reset)
    f.time = reset
    var before: J3Thread? = null
    f.afterStart = {
      // The turn ran and a new limit ended it; the user pressed Cancel on that note, with no wish on it.
      f.store.update(f.id) { it.copy(outcome = TurnOutcome.LIMITED, limitedUntil = reset + 3600) }
      before = f.thread()
      f.store.withdrawContinue(f.id)
      f.store.cancelContinue(f.id)
    }
    f.scheduler.tick()
    assertEquals(listOf(f.id), f.sent)
    assertEquals(before, f.thread())
  }

  @Test
  fun `Codex on 356d6c4da2 - a Cancel or Dismiss is claimed at the press, so a continue on its way is not sent before the press is written`() = withTempHome {
    // Pressed between the decision and the sending; nothing of the press is written yet.
    val f = fixture()
    f.store.setContinueAt(f.id, reset)
    f.time = reset
    f.meanwhile = { f.store.withdrawContinue(f.id) }
    f.scheduler.tick()
    assertEquals(emptyList<String>(), f.sent)
    // Pressed before the tick, the writing of it still to come.
    val g = fixture()
    g.store.setContinueAt(g.id, reset)
    g.time = reset
    g.store.withdrawContinue(g.id)
    g.scheduler.tick()
    assertEquals(emptyList<String>(), g.sent)
    // "Continue at reset" pressed again after it is the user's new wish.
    val h = fixture()
    h.store.withdrawContinue(h.id)
    h.store.allowContinue(h.id)
    h.store.setContinueAt(h.id, reset)
    h.time = reset
    h.scheduler.tick()
    assertEquals(listOf(h.id), h.sent)
    // A limit written after the press is another one: its wish is not held back by the claim on the earlier one.
    val k = fixture()
    k.store.withdrawContinue(k.id)
    k.store.update(k.id) { it.copy(finishedAt = 500) }
    k.store.setContinueAt(k.id, reset)
    k.time = reset
    k.scheduler.tick()
    assertEquals(listOf(k.id), k.sent)
  }

  @Test
  fun `Codex on 25e4222f3d - a Cancel or Dismiss written late takes back only the wish it was pressed on`() = withTempHome {
    // Cancel pressed, its writing delayed past a later limit whose wish was noted: that wish stays.
    val f = fixture()
    f.store.setContinueAt(f.id, reset)
    f.store.withdrawContinue(f.id)
    f.store.update(f.id) { it.copy(finishedAt = 500) }
    f.store.setContinueAt(f.id, reset + 60)
    f.store.cancelContinue(f.id)
    assertEquals(reset + 60, f.thread().continueAt)
    // The same with Dismiss: the later limit's note is not closed and its wish stays.
    val g = fixture()
    g.store.setContinueAt(g.id, reset)
    g.store.withdrawContinue(g.id)
    g.store.update(g.id) { it.copy(finishedAt = 500) }
    g.store.setContinueAt(g.id, reset + 60)
    g.store.dismissLimit(g.id)
    assertEquals(false to (reset + 60), g.thread().let { it.limitDismissed to it.continueAt })
    // Written in time, they act as before.
    val h = fixture()
    h.store.setContinueAt(h.id, reset)
    h.store.withdrawContinue(h.id)
    h.store.dismissLimit(h.id)
    assertEquals(true to null, h.thread().let { it.limitDismissed to it.continueAt })
  }

  @Test
  fun `Codex on 25e4222f3d - a wish noted late for a limit the user already cancelled on is not noted, also after a restart`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/x/alpha", "replay", null, "T").id
    val written = store.update(id) { it.copy(outcome = TurnOutcome.LIMITED, finishedAt = 400, limitedUntil = reset) }
    store.setContinueAt(id, reset)
    store.withdrawContinue(id)
    store.cancelContinue(id)
    noteOnLimit(store, written, j3.settings.OnLimit.RESUME_AT_RESET)
    assertNull(store.get(id)!!.continueAt)
    assertNull(ThreadStore().get(id)!!.continueAt)
  }

  @Test
  fun `Codex on c97329f2f8 - a wish noted for a limit is refused in the very step that writes it once the user took one back`() = withTempHome {
    val f = fixture()
    val seen = f.thread().updatedAt
    f.store.withdrawContinue(f.id)
    f.store.setContinueAt(f.id, reset, seenUpdatedAt = seen, unlessWithdrawn = true)
    assertNull(f.thread().continueAt)
    // The button's own wish is not held back: it clears the claim first.
    f.store.allowContinue(f.id)
    f.store.setContinueAt(f.id, reset, seenUpdatedAt = seen, unlessWithdrawn = true)
    assertEquals(reset, f.thread().continueAt)
  }

  @Test
  fun `issue 10 - a thread of a project taken out of j3 does not go on by itself, and keeps its wish until it is back`() = withTempHome {
    val f = fixture()
    f.store.setContinueAt(f.id, reset)
    f.hidden = true
    f.time = reset + 5
    f.scheduler.tick()
    assertEquals(emptyList<String>(), f.sent)
    assertEquals(reset, f.thread().continueAt)
    f.hidden = false
    f.scheduler.tick()
    assertEquals(listOf(f.id), f.sent)
  }

  @Test
  fun `Codex on cd3aa92004cc - a thread whose project goes between the look and the start of the turn does not go on`() = withTempHome {
    val f = fixture()
    f.queued = true
    f.store.setContinueAt(f.id, reset)
    f.time = reset + 5
    f.scheduler.tick()
    // The removal comes while the turn waits in the queue.
    f.hidden = true
    assertEquals(false, f.start())
    assertEquals(emptyList<String>(), f.sent)
  }
}
