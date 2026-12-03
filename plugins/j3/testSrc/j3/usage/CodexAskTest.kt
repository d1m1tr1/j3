package j3.usage

import j3.threads.J3Thread
import j3.threads.ThreadState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Part 20: Codex is asked for the account's limits when the user opens the popup and while a Codex thread works, and at no other time. */
@OptIn(ExperimentalCoroutinesApi::class)
class CodexAskTest {
  private fun thread(agent: String, state: ThreadState) = J3Thread("t", "T", "/p", agent, null, state, null, 0, 0)

  @Test
  fun `a Codex thread works only in the state Working, and no other agent's thread counts`() {
    assertTrue(codexWorking(listOf(thread("claude", ThreadState.WORKING), thread("codex", ThreadState.WORKING))))
    assertFalse(codexWorking(listOf(thread("claude", ThreadState.WORKING), thread("replay", ThreadState.WORKING))))
    for (state in ThreadState.entries - ThreadState.WORKING) assertFalse(codexWorking(listOf(thread("codex", state))), state.name)
    assertFalse(codexWorking(emptyList()))
  }

  @Test
  fun `Codex is asked again five minutes after it was last asked, at once when it never was`() {
    assertEquals(5 * 60_000L, CODEX_EVERY_MS)
    assertEquals(0, codexAskIn(null, 1_000_000))
    assertEquals(CODEX_EVERY_MS, codexAskIn(1_000_000, 1_000_000))
    assertEquals(60_000, codexAskIn(1_000_000, 1_000_000 + 4 * 60_000))
    assertEquals(0, codexAskIn(1_000_000, 1_000_000 + 6 * 60_000))
    // A clock that went back does not make the wait longer than the interval.
    assertEquals(CODEX_EVERY_MS, codexAskIn(1_000_000, 0))
  }

  @Test
  fun `nothing is asked while no Codex thread works, however long the app is open`() = runTest {
    val working = MutableStateFlow(false)
    var asked = 0
    val job = launch { askWhileWorking(working, CODEX_EVERY_MS, { null }, { testScheduler.currentTime }) { asked++ } }
    advanceTimeBy(24 * 3_600_000L)
    assertEquals(0, asked)
    job.cancel()
  }

  @Test
  fun `while a Codex thread works Codex is asked at the interval, and no more once it stops`() = runTest {
    val working = MutableStateFlow(false)
    var last: Long? = null
    val asks = ArrayList<Long>()
    val job = launch {
      askWhileWorking(working, CODEX_EVERY_MS, { last }, { testScheduler.currentTime }) {
        last = testScheduler.currentTime
        asks += testScheduler.currentTime
      }
    }
    advanceTimeBy(60_000)
    working.value = true
    runCurrent()
    assertEquals(listOf(60_000L), asks)
    advanceTimeBy(11 * 60_000L)
    assertEquals(listOf(60_000L, 360_000L, 660_000L), asks)
    working.value = false
    advanceTimeBy(3_600_000L)
    assertEquals(3, asks.size)
    // A turn that starts a minute after the last ask does not ask at once: four minutes are left of the interval.
    last = testScheduler.currentTime - 60_000
    working.value = true
    advanceTimeBy(4 * 60_000L - 1)
    assertEquals(3, asks.size)
    advanceTimeBy(2)
    assertEquals(4, asks.size)
    job.cancel()
  }
  @Test
  fun `Codex on 2de392d0b3 - an ask of the user's moves the next ask of a working thread, and an ask that did nothing is not made again at once`() = runTest {
    val working = MutableStateFlow(true)
    var last: Long? = null
    val asks = ArrayList<Long>()
    val job = launch {
      askWhileWorking(working, CODEX_EVERY_MS, { last }, { testScheduler.currentTime }) {
        last = testScheduler.currentTime
        asks += testScheduler.currentTime
      }
    }
    runCurrent()
    assertEquals(listOf(0L), asks)
    // The popup asks at minute four: the thread's next ask is at minute nine, not at minute five.
    advanceTimeBy(4 * 60_000L)
    last = testScheduler.currentTime
    advanceTimeBy(4 * 60_000L)
    assertEquals(listOf(0L), asks)
    advanceTimeBy(60_000L + 1)
    assertEquals(listOf(0L, 540_000L), asks)
    job.cancel()
    // An ask that was passed over, and so noted no time, is tried again after the interval, not in a loop.
    var tried = 0
    val idle = launch { askWhileWorking(working, CODEX_EVERY_MS, { null }, { testScheduler.currentTime }) { tried++ } }
    advanceTimeBy(2 * CODEX_EVERY_MS + 1)
    assertEquals(3, tried)
    idle.cancel()
  }

  @Test
  fun `Codex on 93f91b40f1 - an ask for a working thread that waited its turn is made only if the interval is still over`() {
    val now = 10_000_000L
    assertTrue(codexAutoAskDue(working = true, lastAskedMs = null, nowMs = now))
    assertTrue(codexAutoAskDue(working = true, lastAskedMs = now - CODEX_EVERY_MS, nowMs = now))
    // The user's Refresh ran while this ask waited: it is not made right after it.
    assertFalse(codexAutoAskDue(working = true, lastAskedMs = now - 1_000, nowMs = now))
    assertFalse(codexAutoAskDue(working = false, lastAskedMs = null, nowMs = now))
  }

  @Test
  fun `while Codex is asked its panel says so, and that it did not answer only once it was asked`() {
    val both = listOf("Claude", "Codex")
    assertEquals(listOf("Reported with Claude's next turn", "Asking Codex…"), usagePanels(emptyList(), both, 1_800_000_000, java.time.ZoneOffset.UTC, asking = setOf("Codex")).map { it.note })
    assertEquals(listOf("Reported with Claude's next turn", "Codex did not answer. Is it signed in?"), usagePanels(emptyList(), both, 1_800_000_000, java.time.ZoneOffset.UTC).map { it.note })
    // Numbers that are known stay on show while Codex is asked again.
    val known = listOf(AgentLimits("Codex", listOf(UsageLimit("seven_day", null, 10.0, 1_800_400_000)), 1_800_000_000))
    assertEquals(null, usagePanels(known, both, 1_800_000_000, java.time.ZoneOffset.UTC, asking = setOf("Codex"))[1].note)
    // The last known numbers keep their age, in the tooltip of the bar: nothing asks again by itself.
    assertEquals("Codex · as of 2h 0m ago", usageTooltip(known, 1_800_000_000 + 7200).lines().first())
    assertEquals("Codex week 10%", usageBarText(known, 1_800_000_000 + 7200))
  }
}
