package j3.ui

import com.intellij.openapi.application.EDT
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.ui.awt.RelativePoint
import j3.ui.kit.BadgeSize
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing.space as px
import j3.ui.kit.METER_CORNER
import j3.ui.kit.METER_H
import j3.ui.kit.StatusSurface
import j3.ui.kit.USAGE_CARD_WIDTH
import j3.ui.kit.badgeLetter
import j3.ui.windows.J3Icons
import j3.usage.AccountUsageService
import j3.usage.MeterLevel
import j3.usage.UsagePanel
import j3.usage.usagePanels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.RenderingHints
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.JTextArea
import javax.swing.SwingUtilities
import kotlin.math.roundToInt

/**
 * The detail behind the bottom bar's usage line: for each agent how old its numbers are and a row per window, with a
 * bar, the share used in figures, and the reset. Only draws what [usagePanels] says; `Refresh` asks the agents again.
 */
internal object UsagePopup {
  /** The agents that have a panel whether or not anything is known about them. */
  val AGENTS = listOf("Claude", "Codex")

  /** The panels to show: [AGENTS], plus Antigravity when it is installed or has reported limits. */
  internal fun agentsToShow(usage: List<j3.usage.AgentLimits>, antigravityInstalled: Boolean): List<String> =
    if (antigravityInstalled || usage.any { it.agent == "Antigravity" }) AGENTS + "Antigravity" else AGENTS

  /**
   * Opens the popup above [anchor] and returns its panel. Call on the UI thread. Codex and Antigravity are asked for
   * their limits as the popup opens ([ask]; a dev run draws the popup without it), as `Refresh` asks: nothing asks them
   * while the popup is shut and no thread of theirs works.
   */
  fun show(
    anchor: Component, scope: CoroutineScope, service: AccountUsageService = AccountUsageService.getInstance(), ask: Boolean = true,
    motion: () -> j3.ui.kit.SwingMotion? = MotionService::swingOrNull,
  ): JPanel {
    val content = UsageCard()
    val refresh = content.refresh.apply {
      icon = J3Icons.Refresh
      iconTextGap = px(KitSpace.s2)
    }
    var popup: JBPopup? = null
    // Set when the popup has closed: from then on nothing of it is touched again.
    var closed = false
    var asking: DisposableHandle? = null
    // Codex (and Antigravity, when installed) is being asked: its panel says so until the answer, or its absence, is on show.
    var askingNow = false
    fun fill() {
      if (closed) return
      val shown = agentsToShow(service.usage.value, service.antigravityInstalled)
      val askingFor = if (askingNow) shown.filter { it == "Codex" || it == "Antigravity" }.toSet() else emptySet()
      content.showPanels(usagePanels(service.usage.value, shown, System.currentTimeMillis() / 1000, asking = askingFor), askingNow, motion)
      popup?.takeIf { it.isVisible }?.pack(true, true)
    }
    fill()
    fun askNow() {
      askingNow = true
      fill()
      // Over when the answer, or its absence, is on show; also when asking failed. The asking itself is the
      // service's and goes on when the popup closes; only the popup's interest in it ends there.
      asking = service.refresh().invokeOnCompletion {
        SwingUtilities.invokeLater {
          askingNow = false
          if (closed) return@invokeLater
          fill()
        }
      }
    }
    refresh.addActionListener { askNow() }
    if (ask) askNow()
    val made = JBPopupFactory.getInstance().createComponentPopupBuilder(content, refresh)
      .setShowBorder(false).setRequestFocus(true).setFocusable(true).setMovable(true).createPopup()
    popup = made
    // The numbers change while it is open, and "resets in…" moves with the clock.
    val watching = scope.launch(Dispatchers.EDT) { service.usage.collect { fill() } }
    val ticking = scope.launch(Dispatchers.EDT) {
      while (true) {
        delay(30_000)
        fill()
      }
    }
    made.addListener(object : JBPopupListener {
      override fun onClosed(event: LightweightWindowEvent) {
        closed = true
        j3.ui.kit.liveRing(refresh, false, motion())
        watching.cancel()
        ticking.cancel()
        asking?.dispose()
      }
    })
    val size = content.preferredSize
    made.show(RelativePoint(anchor, Point(anchor.width - size.width, -size.height - px(KitSpace.s2))))
    return content
  }
}

/** The popup keeps its Refresh button in place when a live reading changes. */
internal class UsageCard(
  private val surface: StatusSurface = StatusSurface(),
  private val cardWidth: Int = px(USAGE_CARD_WIDTH),
) : JPanel(BorderLayout(0, px(KitSpace.s3))) {
  private val pad = px(KitSpace.s4)
  private val gap = px(KitSpace.s2)
  private val type = surface.type
  private val body = JPanel().apply {
    isOpaque = false
    layout = BoxLayout(this, BoxLayout.Y_AXIS)
  }
  val refresh = surface.action(statusWord("usage.refresh"), USAGE_CARD_WIDTH, KitColor.Ink, framed = true) {}

  init {
    isOpaque = false
    border = BorderFactory.createEmptyBorder(pad, pad, pad, pad)
    getAccessibleContext().accessibleName = statusWord("usage.title")
    add(words(statusWord("usage.title"), type.bodyStrong), BorderLayout.NORTH)
    add(body, BorderLayout.CENTER)
    add(line(end = refresh), BorderLayout.SOUTH)
  }

  override fun getPreferredSize() = Dimension(cardWidth, super.getPreferredSize().height)

  override fun paintComponent(g: Graphics) {
    val arc = px(KitRadius.popup) * 2
    val copy = g.create() as Graphics2D
    try {
      copy.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      copy.color = surface.color(KitColor.SurfaceIsland)
      copy.fillRoundRect(0, 0, width, height, arc, arc)
      copy.color = surface.color(KitColor.Border)
      copy.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
    }
    finally {
      copy.dispose()
    }
  }

  fun showPanels(panels: List<UsagePanel>, asking: Boolean, motion: () -> j3.ui.kit.SwingMotion? = MotionService::swingOrNull) {
    refresh.isEnabled = !asking
    refresh.text = statusWord(if (asking) "usage.asking" else "usage.refresh")
    if (asking) {
      val ring = j3.ui.kit.liveRing(refresh, true, motion())
      refresh.icon = ring
      refresh.disabledIcon = ring
    }
    else {
      j3.ui.kit.liveRing(refresh, false, motion())
      refresh.icon = J3Icons.Refresh
      refresh.disabledIcon = null
    }
    body.removeAll()
    for (panel in panels) {
      if (body.componentCount > 0) body.add(Box.createVerticalStrut(px(KitSpace.s3)))
      val heading = line(badge(panel.agent), words(panel.agent, type.bodyStrong), note(panel.asOf))
      body.add(heading)
      for (row in panel.rows) {
        body.add(Box.createVerticalStrut(gap))
        val ink = when (row.level) {
          MeterLevel.NORMAL -> KitColor.Ink
          MeterLevel.HIGH -> KitColor.Warning
          MeterLevel.FULL -> KitColor.Danger
        }
        val figure = words(row.percent?.let { "$it%" } ?: "–", type.body, ink)
        val label = wrapped(row.label, type.body, KitColor.Ink, cardWidth - 2 * pad - gap - figure.preferredSize.width)
        val bar = row.percent?.let { meter(row.label, it) }
        val remaining = cardWidth - 2 * pad - label.preferredSize.width - figure.preferredSize.width - 2 * gap
        if (remaining < px(KitSpace.s8)) {
          body.add(line(start = label, end = figure))
          if (bar != null) {
            body.add(Box.createVerticalStrut(px(KitSpace.s1)))
            body.add(line(center = bar))
          }
        }
        else body.add(line(label, bar, figure))
        if (row.detail.isNotBlank()) body.add(line(end = note(row.detail)))
      }
      panel.note?.let {
        body.add(Box.createVerticalStrut(px(KitSpace.s1)))
        body.add(line(center = note(it)))
      }
    }
    revalidate()
    repaint()
  }

  private fun line(start: JComponent? = null, center: JComponent? = null, end: JComponent? = null) =
    JPanel(BorderLayout(gap, 0)).apply {
      isOpaque = false
      if (start != null) add(start, BorderLayout.WEST)
      if (center != null) add(center, BorderLayout.CENTER)
      if (end != null) add(end, BorderLayout.EAST)
      maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
    }

  private fun words(text: String, face: Font, ink: KitColor = KitColor.Ink) = surface.label().apply {
    font = face
    foreground = surface.color(ink)
    this.text = text
  }

  private fun note(text: String) = wrapped(text, type.secondary, KitColor.InkMuted, cardWidth - pad * 2)

  private fun wrapped(text: String, face: Font, ink: KitColor, limit: Int): JComponent {
    val single = words(text, face, ink)
    if (single.preferredSize.width <= limit) return single
    return JTextArea(text).apply {
      font = face
      foreground = surface.color(ink)
      isEditable = false
      isFocusable = false
      isOpaque = false
      border = null
      lineWrap = true
      wrapStyleWord = true
      val available = limit.coerceAtLeast(1)
      setSize(available, Short.MAX_VALUE.toInt())
      preferredSize = Dimension(available, preferredSize.height)
    }
  }

  private fun badge(agent: String): JLabel = usageAgentBadge(agent, surface)

  private fun meter(label: String, percent: Int): JProgressBar = object : JProgressBar(0, 100) {
    init {
      isOpaque = false
      border = null
      getAccessibleContext().accessibleName = label
      value = percent
      preferredSize = Dimension(px(KitSpace.s8), px(METER_H))
    }

    override fun paintComponent(g: Graphics) {
      val high = px(METER_H)
      val top = (height - high) / 2
      val arc = px(METER_CORNER) * 2
      g.color = surface.color(KitColor.SurfaceControl)
      g.fillRoundRect(0, top, width, high, arc, arc)
      g.color = surface.color(KitColor.Accent)
      g.fillRoundRect(0, top, (width * value / 100.0).roundToInt(), high, arc, arc)
    }
  }
}

/** The badge token for an agent in the usage popup and compact bottom status bar. */
internal fun usageAgentColor(agent: String): KitColor = when (agent.lowercase()) {
  "claude" -> KitColor.AgentClaude
  "codex" -> KitColor.AgentCodex
  "antigravity" -> KitColor.AgentAntigravity
  else -> KitColor.AgentReplay
}

/** Shared rounded-square letter badge for an agent in [UsagePopup] and [UsageWidget]. */
internal fun usageAgentBadge(agent: String, surface: StatusSurface): JLabel {
  val id = agent.lowercase()
  val ground = usageAgentColor(id)
  val face = if (ground == KitColor.AgentReplay) KitColor.Ink else KitColor.InkOnAgent
  return object : JLabel(badgeLetter(id, agent), javax.swing.SwingConstants.CENTER) {
    init {
      font = surface.type.badge
      foreground = surface.color(face)
      val side = maxOf(px(BadgeSize.Inline.px), getFontMetrics(font).height + px(KitSpace.s0_5))
      preferredSize = Dimension(side, side)
    }

    override fun paintComponent(g: Graphics) {
      val arc = px(KitRadius.control) * 2
      g.color = surface.color(ground)
      g.fillRoundRect(0, (height - width) / 2, width, width, arc, arc)
      super.paintComponent(g)
    }
  }
}
