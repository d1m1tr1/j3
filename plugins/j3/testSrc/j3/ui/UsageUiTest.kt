package j3.ui

import j3.ui.kit.KitColor
import j3.ui.kit.LiveRingIcon
import j3.ui.kit.STATUS_USAGE_WIDTH
import j3.ui.kit.StatusSurface
import j3.usage.AgentLimits
import j3.usage.MeterLevel
import j3.usage.UsageLimit
import j3.usage.usageBarItems
import j3.usage.usagePanels
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import javax.swing.SwingUtilities

class UsageUiTest {
  @Test
  fun `Antigravity uses its own badge colour and appears only when installed or reported`() {
    assertEquals(KitColor.AgentClaude, usageAgentColor("Claude"))
    assertEquals(KitColor.AgentCodex, usageAgentColor("Codex"))
    assertEquals(KitColor.AgentAntigravity, usageAgentColor("Antigravity"))
    assertEquals(KitColor.AgentReplay, usageAgentColor("Other"))

    assertEquals(listOf("Claude", "Codex"), UsagePopup.agentsToShow(emptyList(), antigravityInstalled = false))
    assertEquals(listOf("Claude", "Codex", "Antigravity"), UsagePopup.agentsToShow(emptyList(), antigravityInstalled = true))
    val withAgy = listOf(AgentLimits("Antigravity", listOf(UsageLimit("five_hour", null, 20.0, null)), 100L))
    assertEquals(listOf("Claude", "Codex", "Antigravity"), UsagePopup.agentsToShow(withAgy, antigravityInstalled = false))
  }

  @Test
  fun `UsageCard shows LiveRingIcon while asking and restores Refresh icon when idle`() {
    SwingUtilities.invokeAndWait {
      val surface = StatusSurface(dark = true)
      val card = UsageCard(surface)
      val panels = usagePanels(emptyList(), listOf("Claude", "Codex", "Antigravity"), 1_000L, asking = setOf("Codex", "Antigravity"))
      card.showPanels(panels, asking = true, motion = { null })
      assertFalse(card.refresh.isEnabled)
      assertTrue(card.refresh.icon is LiveRingIcon, "expected kit LiveRingIcon while asking")
      assertEquals(card.refresh.icon, card.refresh.disabledIcon)

      card.showPanels(panels, asking = false, motion = { null })
      assertTrue(card.refresh.isEnabled)
      assertFalse(card.refresh.icon is LiveRingIcon, "expected Refresh icon restored when idle")
      assertNull(card.refresh.disabledIcon)
    }
  }

  @Test
  fun `compact UsageBarIcon fits Claude Codex and Antigravity inside STATUS_USAGE_WIDTH`() {
    SwingUtilities.invokeAndWait {
      val now = 1_700_000_000L
      val usage = listOf(
        AgentLimits("Claude", listOf(UsageLimit("seven_day", null, 47.0, now + 86_400)), now),
        AgentLimits("Codex", listOf(UsageLimit("seven_day", null, 65.0, now + 86_400)), now),
        AgentLimits("Antigravity", listOf(UsageLimit("five_hour", null, 42.0, now + 3_600), UsageLimit("seven_day", null, 11.0, now + 86_400)), now),
      )
      val items = usageBarItems(usage, now)
      assertEquals(listOf("Claude", "Codex", "Antigravity"), items.map { it.agent })
      assertEquals(MeterLevel.NORMAL, items.first().parts.first().level)
      val icon = UsageBarIcon(items, StatusSurface(dark = true))
      assertTrue(icon.iconWidth in 1..STATUS_USAGE_WIDTH, "compact bar width=${icon.iconWidth} exceeds $STATUS_USAGE_WIDTH")
    }
  }

  @Test
  fun `UsageBarIcon drops whole trailing groups rather than clipping past STATUS_USAGE_WIDTH`() {
    SwingUtilities.invokeAndWait {
      val now = 1_700_000_000L
      val usage = listOf(
        AgentLimits("Claude", listOf(UsageLimit("five_hour", null, 100.0, now + 3_600), UsageLimit("seven_day", null, 100.0, now + 86_400)), now),
        AgentLimits("Codex", listOf(UsageLimit("five_hour", null, 100.0, now + 3_600), UsageLimit("seven_day", null, 100.0, now + 86_400)), now),
        AgentLimits("Antigravity", listOf(
          UsageLimit("five_hour", null, 100.0, now + 3_600),
          UsageLimit("seven_day", null, 100.0, now + 86_400),
          UsageLimit("agy_3p_five_hour", null, 100.0, now + 3_600),
          UsageLimit("agy_3p_seven_day", null, 100.0, now + 86_400),
        ), now),
      )
      val items = usageBarItems(usage, now)
      val icon = UsageBarIcon(items, StatusSurface(dark = true))
      assertTrue(icon.iconWidth in 1..STATUS_USAGE_WIDTH, "overflowing bar width=${icon.iconWidth} exceeds $STATUS_USAGE_WIDTH")
      assertTrue(icon.shownAgents.size < items.size, "expected fewer than all ${items.size} whole groups to fit")
      assertEquals(items.take(icon.shownAgents.size).map { it.agent }, icon.shownAgents)
    }
  }
}
