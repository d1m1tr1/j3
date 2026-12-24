package j3.ui

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.CustomStatusBarWidget
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import j3.ui.kit.BadgeSize
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing.space as px
import j3.ui.kit.STATUS_USAGE_WIDTH
import j3.ui.kit.StatusSurface
import j3.ui.kit.badgeLetter
import j3.ui.kit.statusHost
import j3.usage.AccountUsageService
import j3.usage.MeterLevel
import j3.usage.UsageBarItem
import j3.usage.usageBarItems
import j3.usage.usageBarText
import j3.usage.usageTooltip
import j3.workspace.J3Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.Icon
import javax.swing.JComponent

/** The agents' account limits, in the bottom bar: `[C] w 47%  [X] w 65%  [A] 5h 42% · w 11%`. A click opens the detail. */
internal class UsageWidgetFactory : StatusBarWidgetFactory {
  override fun getId(): String = ID
  override fun getDisplayName(): String = statusWord("usage.widget")
  override fun isAvailable(project: Project): Boolean = J3Workspace.isWorkspace(project)
  override fun createWidget(project: Project, scope: CoroutineScope): StatusBarWidget = UsageWidget(scope)
  override fun canBeEnabledOn(statusBar: StatusBar): Boolean = true

  companion object {
    const val ID = "j3.Usage"
  }
}

private class UsageWidget(private val scope: CoroutineScope) : CustomStatusBarWidget {
  private val service = AccountUsageService.getInstance()
  private val surface = StatusSurface()
  private val button = surface.action("", STATUS_USAGE_WIDTH) { open() }

  override fun ID(): String = UsageWidgetFactory.ID
  override fun getComponent(): JComponent = button

  private fun open() {
    UsagePopup.show(button, scope, service)
  }

  override fun install(statusBar: StatusBar) {
    button.statusHost(statusBar.component)
    fun update() {
      val usage = service.usage.value
      val now = System.currentTimeMillis() / 1000
      val items = usageBarItems(usage, now)
      val fullText = usageBarText(usage, now)
      if (items.isEmpty()) {
        button.icon = null
        button.text = statusWord("usage.empty")
      }
      else {
        button.text = ""
        button.icon = UsageBarIcon(items, surface)
      }
      button.accessibleContext.accessibleName = fullText.ifEmpty { statusWord("usage.empty") }
      button.toolTipText = usageTooltip(usage, now).ifEmpty { statusWord("usage.hint") }
      statusBar.updateWidget(ID())
    }
    scope.launch(Dispatchers.EDT) { service.usage.collect { update() } }
    // Expired limits leave the bar even when no new report arrives.
    scope.launch(Dispatchers.EDT) {
      while (true) {
        delay(60_000)
        update()
      }
    }
  }
}

/** Draws compact agent badge icons + `5h`/`w` labels + percentages on one horizontal midline, dropping whole trailing groups past [maxWidth]. */
internal class UsageBarIcon(
  private val items: List<UsageBarItem>,
  private val surface: StatusSurface,
  private val maxWidth: Int = px(STATUS_USAGE_WIDTH),
) : Icon {
  private val badgeSide = px(BadgeSize.Inline.px)
  private val badgeGap = px(KitSpace.s1_5)
  private val pairGap = px(KitSpace.s0_5)
  private val sepGap = px(KitSpace.s1)
  private val itemGap = px(KitSpace.s3)
  private val heightPx = maxOf(badgeSide, surface.type.secondary.size + px(KitSpace.s1))

  private fun fontMetrics(c: Component?) =
    (c ?: javax.swing.JLabel()).getFontMetrics(surface.type.secondary)

  private fun itemWidth(item: UsageBarItem, fm: java.awt.FontMetrics, sepW: Int): Int {
    var w = badgeSide + badgeGap
    for ((j, part) in item.parts.withIndex()) {
      if (j > 0) w += sepGap + sepW + sepGap
      w += fm.stringWidth(part.label) + pairGap + fm.stringWidth(part.value)
    }
    return w
  }

  private fun fitting(fm: java.awt.FontMetrics, limit: Int): Pair<List<UsageBarItem>, Int> {
    val sepW = fm.stringWidth("·")
    val kept = mutableListOf<UsageBarItem>()
    var total = 0
    for (item in items) {
      val extra = (if (kept.isEmpty()) 0 else itemGap) + itemWidth(item, fm, sepW)
      if (kept.isNotEmpty() && total + extra > limit) break
      kept += item
      total += extra
    }
    return kept to total
  }

  internal val shownAgents: List<String>
    get() = fitting(fontMetrics(null), maxWidth).first.map { it.agent }

  override fun getIconHeight(): Int = heightPx

  override fun getIconWidth(): Int = fitting(fontMetrics(null), maxWidth).second

  override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
      val fm = g2.getFontMetrics(surface.type.secondary)
      val bfm = g2.getFontMetrics(surface.type.badge)
      val limit = if (c != null && c.width > 0) minOf(maxWidth, c.width) else maxWidth
      val (visible, _) = fitting(fm, limit)
      val midY = y + heightPx / 2
      val textY = midY + (fm.ascent - fm.descent) / 2
      val badgeTop = midY - badgeSide / 2
      val arc = px(KitRadius.control) * 2
      val sepW = fm.stringWidth("·")
      var cx = x
      for ((i, item) in visible.withIndex()) {
        if (i > 0) cx += itemGap
        val id = item.agent.lowercase()
        val ground = usageAgentColor(id)
        val face = if (ground == KitColor.AgentReplay) KitColor.Ink else KitColor.InkOnAgent
        g2.color = surface.color(ground)
        g2.fillRoundRect(cx, badgeTop, badgeSide, badgeSide, arc, arc)
        val letter = badgeLetter(id, item.agent)
        g2.font = surface.type.badge
        g2.color = surface.color(face)
        g2.drawString(letter, cx + (badgeSide - bfm.stringWidth(letter)) / 2, midY + (bfm.ascent - bfm.descent) / 2)
        cx += badgeSide + badgeGap
        g2.font = surface.type.secondary
        for ((j, part) in item.parts.withIndex()) {
          if (j > 0) {
            cx += sepGap
            g2.color = surface.color(KitColor.InkMuted)
            g2.drawString("·", cx, textY)
            cx += sepW + sepGap
          }
          g2.color = surface.color(KitColor.InkMuted)
          g2.drawString(part.label, cx, textY)
          cx += fm.stringWidth(part.label) + pairGap
          val ink = when (part.level) {
            MeterLevel.NORMAL -> KitColor.Ink
            MeterLevel.HIGH -> KitColor.Warning
            MeterLevel.FULL -> KitColor.Danger
          }
          g2.color = surface.color(ink)
          g2.drawString(part.value, cx, textY)
          cx += fm.stringWidth(part.value)
        }
      }
    }
    finally {
      g2.dispose()
    }
  }
}
