package j3.dev

import j3.ui.MotionService
import j3.ui.kit.StatusSurface
import j3.ui.UsageBarIcon
import j3.ui.UsageCard
import j3.usage.AgentLimits
import j3.usage.UsageLimit
import j3.usage.usageBarItems
import j3.usage.usagePanels
import javax.swing.JLabel

/** usage-shots: the usage of the bottom bar and its popup with Antigravity's group, calm and while it asks (#101), from made-up limits. Asks no agent. */
internal suspend fun usageShots(): String {
  val now = System.currentTimeMillis() / 1000
  val claude = AgentLimits("Claude", listOf(UsageLimit("seven_day", null, 47.0, now + 3 * 86_400)), now)
  val codex = AgentLimits("Codex", listOf(UsageLimit("seven_day", null, 65.0, now + 2 * 86_400)), now)
  val antigravity = AgentLimits("Antigravity", listOf(UsageLimit("five_hour", null, 42.0, now + 17_100), UsageLimit("seven_day", null, 11.0, now + 6 * 86_400)), now)
  val full = AgentLimits("Antigravity", listOf(
    UsageLimit("five_hour", "rejected", 100.0, now + 3_600), UsageLimit("seven_day", null, 84.0, now + 86_400),
    UsageLimit("agy_3p_five_hour", null, 30.0, now + 3_600), UsageLimit("agy_3p_seven_day", null, 12.0, now + 86_400)), now)
  val agents = listOf("Claude", "Codex", "Antigravity")
  return "pictures=" + drawSheets("usage", listOf(
    Triple("bar", 110) { sheet ->
      for ((row, usage) in listOf(listOf(claude, codex, antigravity), listOf(claude, codex, full), listOf(antigravity)).withIndex()) {
        sheet.put(javax.swing.JPanel(java.awt.BorderLayout()).apply { isOpaque = false; add(JLabel(UsageBarIcon(usageBarItems(usage, now), StatusSurface())).apply { horizontalAlignment = JLabel.LEFT }) }, 24, 12 + 32 * row, 672, 24)
      }
    },
    Triple("card", 480) { sheet ->
      for ((x, asking) in listOf(0 to false, 360 to true)) {
        val card = UsageCard()
        card.showPanels(usagePanels(if (asking) listOf(claude) else listOf(claude, codex, antigravity), agents, now, asking = if (asking) setOf("Codex", "Antigravity") else emptySet()), asking, MotionService::swingOrNull)
        sheet.put(card, x, 16, card.preferredSize.width, card.preferredSize.height)
        // Ends the ring of a card that nobody sees any more.
        card.showPanels(emptyList(), false, MotionService::swingOrNull)
      }
    },
  ))
}
