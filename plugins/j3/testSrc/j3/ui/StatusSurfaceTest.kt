package j3.ui

import j3.ui.kit.KitColor
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing.space as px
import j3.ui.kit.KitSwingType
import j3.ui.kit.STATUS_BAR_H
import j3.ui.kit.STATUS_SELECTION_WIDTH
import j3.ui.kit.STATUS_USAGE_WIDTH
import j3.ui.kit.StatusSurface
import j3.ui.kit.USAGE_CARD_WIDTH
import j3.ui.kit.statusHost
import j3.usage.MeterLevel
import j3.usage.UsagePanel
import j3.usage.UsageRow
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.Font
import java.awt.GridBagLayout
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StatusSurfaceTest {
  @Test
  fun `separate east widgets leave the breadcrumb space and the host drives each visible action`() = onEdt {
    for (dark in listOf(false, true)) {
      val surface = surface(dark, 13)
      val bar = JPanel(BorderLayout())
      val east = JPanel(GridBagLayout()).apply { background = surface.color(KitColor.SurfaceFrame) }
      val crumb = surface.label().apply { text = "j3 › Design review › turn 8" }
      val left = surface.line(crumb)
      val clicks = mutableListOf<String>()
      val selection = surface.action("12–20 → Fix paste into composer", STATUS_SELECTION_WIDTH) { clicks.add("selection") }
      val needs = surface.action("1 needs you", STATUS_SELECTION_WIDTH) { clicks.add("needs") }
      val working = surface.label().apply { text = "2 working" }
      val context = surface.label().apply { text = "Context 37%" }
      val facts = surface.line(selection, needs, working, context)
      val usage = surface.action("Claude week 17%     Codex week 42%     Other account", STATUS_USAGE_WIDTH) {}
      facts.statusHost(bar)
      usage.statusHost(bar)
      east.add(surface.label().apply { text = "1:1   LF   UTF-8" })
      east.add(facts)
      east.add(usage)
      bar.add(left, BorderLayout.CENTER)
      bar.add(east, BorderLayout.EAST)

      fun press(key: Int) {
        val binding = facts.inputMap.get(KeyStroke.getKeyStroke(key, 0))
        facts.actionMap.get(binding).actionPerformed(ActionEvent(facts, ActionEvent.ACTION_PERFORMED, ""))
      }
      fun resize(width: Int) {
        bar.setSize(px(width), px(STATUS_BAR_H))
        capture(bar, "${name(dark)}-status-$width")
        assertTrue(left.width >= bar.width / 4)
        assertTrue(crumb.width > 0)
        assertTrue(usage.width > 0 && facts.width > 0)
        assertTrue(east.x + east.width <= bar.width)
      }

      resize(1280)
      val wide = usage.width
      press(KeyEvent.VK_ENTER)
      press(KeyEvent.VK_DOWN)
      assertEquals(needs.text, facts.accessibleContext.accessibleName)
      press(KeyEvent.VK_SPACE)
      press(KeyEvent.VK_UP)
      press(KeyEvent.VK_ENTER)
      assertEquals(listOf("selection", "needs", "selection"), clicks)
      resize(640)
      assertTrue(usage.width < wide)
      assertTrue(needs.width > 0)
      selection.isVisible = false
      resize(640)
      press(KeyEvent.VK_ENTER)
      assertEquals("needs", clicks.last())
      needs.isVisible = false
      resize(640)
      press(KeyEvent.VK_SPACE)
      assertEquals(4, clicks.size)
      selection.isVisible = true
      needs.isVisible = true
      resize(1280)
      assertEquals(wide, usage.width)
    }
  }

  @Test
  fun `status facts stay on one line and zero width actions leave the focus cycle`() = onEdt {
    for (dark in listOf(false, true)) {
      val surface = surface(dark, 13)
      var opened = 0
      val selection = surface.action("12–20 → Fix paste into composer", STATUS_SELECTION_WIDTH) { opened++ }
      val usage = surface.action("Claude week 17%     Codex week 42%", STATUS_USAGE_WIDTH) { opened++ }
      val facts = listOf("Markdown", "read-only", "1 working", "Context 37%").map { word ->
        surface.label().apply { text = word }
      }
      val line = surface.line(selection, *facts.toTypedArray(), usage)
      val full = line.preferredSize
      assertEquals(px(STATUS_BAR_H), full.height)
      for (width in listOf(full.width, px(240), px(60), px(20), full.width)) {
        line.setSize(width, full.height)
        line.doLayout()
        val shown = line.components.filter { it.width > 0 }
        for (item in shown) {
          assertEquals(0, item.y)
          assertTrue(item.x >= 0 && item.x + item.width <= width)
        }
        for ((left, right) in shown.zipWithNext()) assertEquals(px(KitSpace.s4), right.x - left.x - left.width)
        for (action in listOf(selection, usage)) assertEquals(action.width > 0, action.isFocusable)
        if (width == px(60)) {
          assertEquals(listOf(usage), shown)
          assertEquals(px(KitSpace.s3), usage.x)
        }
        if (width == px(240)) capture(line, "${name(dark)}-status-narrow")
      }
      capture(line, "${name(dark)}-status")
      press(selection, KeyEvent.VK_ENTER)
      press(usage, KeyEvent.VK_SPACE)
      assertEquals(2, opened)
      assertEquals(surface.color(KitColor.InkMuted), usage.foreground)
      usage.model.isRollover = true
      assertEquals(surface.color(KitColor.Ink), usage.foreground)
      usage.model.isRollover = false
      assertEquals(surface.color(KitColor.InkMuted), usage.foreground)
    }
  }

  @Test
  fun `the usage card reports measured shares and keeps the refresh action across updates`() = onEdt {
    val readings = listOf(
      UsagePanel("Claude", "as of 18:08", listOf(UsageRow("Weekly limit", 17, MeterLevel.NORMAL, "resets in 5d 14h")), null),
      UsagePanel("Codex", "as of now", listOf(UsageRow("Weekly limit", 42, MeterLevel.NORMAL, "resets in 4d 11h")), null),
    )
    for (dark in listOf(false, true)) {
      val card = UsageCard(surface(dark, 13))
      card.showPanels(readings, asking = false)
      assertEquals(px(USAGE_CARD_WIDTH), card.preferredSize.width)
      card.setSize(card.preferredSize)
      capture(card, "${name(dark)}-usage")
      val meters = children(card).filterIsInstance<JProgressBar>()
      assertEquals(listOf(17, 42), meters.map { it.value })
      assertTrue(meters.all { it.width > 0 && it.accessibleContext.accessibleName == "Weekly limit" })
      val refresh = card.refresh
      var calls = 0
      refresh.addActionListener { calls++ }
      card.showPanels(readings, asking = true)
      assertSame(refresh, card.refresh)
      assertFalse(refresh.isEnabled)
      refresh.doClick(0)
      assertEquals(0, calls)
      card.showPanels(readings, asking = false)
      press(refresh, KeyEvent.VK_ENTER)
      assertEquals(1, calls)
    }
  }

  @Test
  fun `a missing share has no meter and a reached limit still has words in large text`() = onEdt {
    val rows = listOf(
      UsageRow("Weekly limit with extra usage", 95, MeterLevel.HIGH, "high · resets in 5d 14h"),
      UsageRow("5-hour limit", null, MeterLevel.FULL, "reached"),
    )
    for (dark in listOf(false, true)) {
      val card = UsageCard(surface(dark, 18))
      card.showPanels(listOf(UsagePanel("Claude", "as of now", rows, null), UsagePanel("Codex", "", emptyList(), "Asking Codex…")), true)
      card.setSize(card.preferredSize)
      capture(card, "${name(dark)}-usage-large")
      val parts = children(card)
      assertEquals(95, parts.filterIsInstance<JProgressBar>().single().value)
      val labels = parts.filterIsInstance<JLabel>().map { it.text }
      assertTrue(labels.containsAll(listOf("reached", "–", "95%", "Asking Codex…")))
    }
  }

  private fun surface(dark: Boolean, base: Int) = StatusSurface(KitSwingType(Font(Font.DIALOG, Font.PLAIN, px(base))), dark)
  private fun name(dark: Boolean) = if (dark) "dark" else "light"

  private fun onEdt(block: () -> Unit) {
    if (SwingUtilities.isEventDispatchThread()) block() else SwingUtilities.invokeAndWait(block)
  }

  private fun press(button: JButton, key: Int) {
    for (released in listOf(false, true)) {
      val binding = button.inputMap.get(KeyStroke.getKeyStroke(key, 0, released))
      button.actionMap.get(binding).actionPerformed(ActionEvent(button, ActionEvent.ACTION_PERFORMED, ""))
    }
  }

  private fun children(parent: Container): List<Component> = buildList {
    for (child in parent.components) {
      add(child)
      if (child is Container) addAll(children(child))
    }
  }

  private fun capture(panel: Container, name: String) {
    panel.doLayout()
    children(panel).filterIsInstance<Container>().forEach { it.doLayout() }
    val image = BufferedImage(panel.width, panel.height, BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    try {
      panel.paint(g)
    }
    finally {
      g.dispose()
    }
    if (System.getenv("J3_STATUS_SHOTS") != "1") return
    val dir = Path.of(System.getenv("TEST_UNDECLARED_OUTPUTS_DIR") ?: "/tmp/j3-48-preview").resolve("status")
    Files.createDirectories(dir)
    assertTrue(ImageIO.write(image, "png", dir.resolve("$name.png").toFile()))
  }
}
