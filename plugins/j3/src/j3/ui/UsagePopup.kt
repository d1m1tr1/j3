package j3.ui

import com.intellij.openapi.application.EDT
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.ui.JBColor
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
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
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Point
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.SwingUtilities

/**
 * The detail behind the bottom bar's usage line: for each agent how old its numbers are and a row per window, with a
 * bar, the share used in figures, and the reset. Only draws what [usagePanels] says; `Refresh` asks the agents again.
 */
internal object UsagePopup {
  /** The agents that have a panel whether or not anything is known about them. */
  val AGENTS = listOf("Claude", "Codex")

  private val AMBER = J3Colors.amber
  private val RED = J3Colors.red

  /**
   * Opens the popup above [anchor] and returns its panel. Call on the UI thread. Codex is asked for its limits as the
   * popup opens ([ask]; a dev run draws the popup without it), as `Refresh` asks: nothing asks it while the popup is shut
   * and no thread of Codex works.
   */
  fun show(anchor: Component, scope: CoroutineScope, service: AccountUsageService = AccountUsageService.getInstance(), ask: Boolean = true): JPanel {
    val content = JPanel()
    content.layout = BoxLayout(content, BoxLayout.Y_AXIS)
    content.border = JBUI.Borders.empty(10, 12)
    val refresh = JButton("Refresh")
    var popup: JBPopup? = null
    // Set when the popup has closed: from then on nothing of it is touched again.
    var closed = false
    var asking: DisposableHandle? = null
    // Codex is being asked: its panel says so until the answer, or its absence, is on show.
    var askingCodex = false
    fun fill() {
      if (closed) return
      content.removeAll()
      for (panel in usagePanels(service.usage.value, AGENTS, System.currentTimeMillis() / 1000, asking = if (askingCodex) setOf("Codex") else emptySet())) content.add(agentPanel(panel))
      val foot = JPanel(FlowLayout(FlowLayout.RIGHT, 0, 0))
      foot.add(refresh)
      content.add(foot)
      content.revalidate()
      content.repaint()
      popup?.takeIf { it.isVisible }?.pack(true, true)
    }
    fill()
    fun askNow() {
      refresh.isEnabled = false
      refresh.text = "Asking…"
      askingCodex = true
      fill()
      // Over when the answer, or its absence, is on show; also when asking failed. The asking itself is the
      // service's and goes on when the popup closes; only the popup's interest in it ends there.
      asking = service.refresh().invokeOnCompletion {
        SwingUtilities.invokeLater {
          askingCodex = false
          if (closed) return@invokeLater
          refresh.isEnabled = true
          refresh.text = "Refresh"
          fill()
        }
      }
    }
    refresh.addActionListener { askNow() }
    if (ask) askNow()
    val made = JBPopupFactory.getInstance().createComponentPopupBuilder(content, refresh)
      .setTitle("Agent usage").setRequestFocus(true).setFocusable(true).setMovable(true).createPopup()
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
        watching.cancel()
        ticking.cancel()
        asking?.dispose()
      }
    })
    val size = content.preferredSize
    made.show(RelativePoint(anchor, Point((anchor.width - size.width - JBUI.scale(24)).coerceAtLeast(0), -size.height - JBUI.scale(44))))
    return content
  }

  private fun agentPanel(panel: UsagePanel): JPanel {
    val grid = JPanel(GridBagLayout())
    grid.border = JBUI.Borders.emptyBottom(10)
    val at = GridBagConstraints()
    at.insets = JBUI.insets(2, 0, 2, 12)
    at.anchor = GridBagConstraints.WEST
    at.gridy = 0
    val name = JBLabel(panel.agent)
    name.font = name.font.deriveFont(Font.BOLD)
    at.gridx = 0
    grid.add(name, at)
    at.gridx = 1
    at.gridwidth = 3
    at.anchor = GridBagConstraints.EAST
    grid.add(dim(panel.asOf), at)
    at.gridwidth = 1
    at.anchor = GridBagConstraints.WEST
    for (row in panel.rows) {
      at.gridy++
      val ink = when (row.level) {
        MeterLevel.NORMAL -> UIUtil.getLabelForeground()
        MeterLevel.HIGH -> AMBER
        MeterLevel.FULL -> RED
      }
      at.gridx = 0
      grid.add(JBLabel(row.label), at)
      at.gridx = 1
      // No bar and no figure for a share nobody measured.
      if (row.percent != null) {
        val bar = JProgressBar(0, 100)
        bar.value = row.percent
        bar.foreground = ink
        bar.preferredSize = Dimension(JBUI.scale(140), bar.preferredSize.height)
        grid.add(bar, at)
      }
      else grid.add(JBLabel(""), at)
      at.gridx = 2
      val figure = JBLabel(row.percent?.let { "$it%" } ?: "–")
      figure.foreground = ink
      grid.add(figure, at)
      at.gridx = 3
      // The state is in the words too ("reached"), not only in the colour.
      grid.add(dim(row.detail), at)
    }
    panel.note?.let { note ->
      at.gridy++
      at.gridx = 0
      at.gridwidth = 4
      grid.add(dim(note), at)
    }
    val whole = JPanel(BorderLayout())
    whole.add(grid, BorderLayout.WEST)
    return whole
  }

  private fun dim(text: String) = JBLabel(text).also { it.foreground = UIUtil.getContextHelpForeground() }
}
