package j3.ui.chat

import j3.usage.ThreadUsage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ContextMeterTest {
  private fun meter(used: Long, size: Long = 1_000) = contextMeter(ThreadUsage(used, size))!!

  @Test
  fun `the level is normal under 80, high from 80 and full from 95`() {
    assertEquals(listOf(79 to MeterLevel.NORMAL, 80 to MeterLevel.HIGH, 94 to MeterLevel.HIGH, 95 to MeterLevel.FULL, 100 to MeterLevel.FULL),
                 listOf(790L, 800L, 940L, 950L, 1_000L).map { meter(it).let { m -> m.percent to m.level } })
    assertEquals(0 to MeterLevel.NORMAL, meter(0).let { it.percent to it.level })
    // The percentage is rounded first: what is written and what is coloured always agree.
    assertEquals(80 to MeterLevel.HIGH, meter(796).let { it.percent to it.level })
    assertEquals(79 to MeterLevel.NORMAL, meter(794).let { it.percent to it.level })
  }

  @Test
  fun `more than the whole context is shown as full, never as more than 100`() {
    assertEquals(100 to MeterLevel.FULL, meter(1_300).let { it.percent to it.level })
    assertEquals(0, meter(-5).percent)
  }

  @Test
  fun `nothing is shown before the agent has reported a context size`() {
    assertNull(contextMeter(null))
    assertNull(contextMeter(ThreadUsage(10, 0)))
    // Limits alone, kept from an earlier session, are not a context reading.
    assertNull(contextMeter(ThreadUsage(0, 0, limits = listOf(j3.usage.UsageLimit("five_hour", null, 10.0, null)))))
  }

  @Test
  fun `the tooltip gives the tokens, and the cost when one is known`() {
    assertEquals("68k of 200k tokens", contextMeter(ThreadUsage(68_000, 200_000))!!.tooltip)
    assertEquals("68k of 200k tokens · $0.42 this session", contextMeter(ThreadUsage(68_000, 200_000, cost = 0.4249, currency = "USD"))!!.tooltip)
    assertEquals("850 of 1.5M tokens · 1.50 EUR this session", contextMeter(ThreadUsage(850, 1_500_000, cost = 1.5, currency = "EUR"))!!.tooltip)
    assertEquals(34, contextMeter(ThreadUsage(68_000, 200_000))!!.percent)
    // Beside the bar in the thread panel: the tokens without the cost, which has its own line there.
    assertEquals("34% · 68k of 200k tokens", barText(contextMeter(ThreadUsage(68_000, 200_000, cost = 0.4249, currency = "USD"))!!))
    assertEquals("96% · almost full · 960 of 1k tokens", barText(meter(960)))
  }

  @Test
  fun `a state that is not normal is said in words too, not by colour alone`() {
    assertEquals("34%", meterText(contextMeter(ThreadUsage(68_000, 200_000))!!))
    assertEquals("80%", meterText(meter(800)))
    assertEquals("96% · almost full", meterText(meter(960)))
  }
}
