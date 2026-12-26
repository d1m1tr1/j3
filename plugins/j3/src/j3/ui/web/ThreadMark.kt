package j3.ui.web

import com.intellij.ide.FileIconProvider
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import j3.agents.AgentDefinitions
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.plainLine
import j3.ui.StateTone
import j3.ui.ThreadStatus
import j3.ui.chat.TabMark
import j3.ui.chat.ThreadTabIcon
import j3.ui.chat.threadTabMark
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Font
import java.awt.FontMetrics
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.geom.Area
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.SwingUtilities

/**
 * The thread of a tab as the bar shows it. [tab]: the badge of its agent, with a dot only while the agent works in this tab
 * ([works]); null for a draft without an agent. [other]: the windows are about another thread.
 */
internal data class ThreadMark(val threadId: String, val name: String, val tab: TabMark?, val other: Boolean, val works: Boolean)

/** Null: the thread is deleted. [selected]: the thread that the windows are about; null counts as another. */
internal fun threadMark(thread: J3Thread?, selected: String?, works: Boolean): ThreadMark? = thread?.let {
  val badge = if (j3.ui.hasNoAgent(it)) null else threadTabMark(it.agentId, AgentDefinitions.byId(it.agentId)?.name ?: it.agentId, ThreadStatus.IDLE)
  ThreadMark(it.id, plainLine(it.title).trim().ifEmpty { "Thread" }, badge?.copy(tone = if (works) StateTone.GREEN else null), selected != it.id, works)
}

/** The agent used the tab in the turn that runs. [actedIn]: the start of the turn of its last call. */
internal fun worksHere(control: BrowserControl, actedIn: Long?, thread: J3Thread?): Boolean =
  control == BrowserControl.AGENT && actedIn != null && thread?.state == ThreadState.WORKING && thread.turnStartedAt == actedIn

internal fun threadMarkTip(mark: ThreadMark?, agent: String, noThread: Boolean = false): String {
  if (mark == null) return browserWord(if (noThread) "thread.none" else "thread.gone")
  return listOfNotNull(
    browserWord("thread.other").takeIf { mark.other }, (browserWord("control.works", agent) + ".").takeIf { mark.works }, browserWord("thread.go", mark.name),
  ).joinToString(" ")
}

/** What the screen reader says of the mark in the bar. */
internal fun threadMarkSaid(mark: ThreadMark?, agent: String, noThread: Boolean = false): String {
  if (mark == null) return browserWord(if (noThread) "thread.none" else "thread.gone")
  return browserWord(if (mark.other) "thread.other.said" else "thread.said", mark.name) + if (mark.works) ", " + browserWord("control.works", agent) else ""
}

/** What the screen reader says of the tab whose page is [title]. */
internal fun tabSaid(title: String, mark: ThreadMark?, noThread: Boolean = false): String = when {
  mark != null -> browserWord("tab.said", title, mark.name)
  noThread -> browserWord("tab.said.none", title)
  else -> "$title, ${browserWord("thread.gone")}"
}

/** What a tab of the editor shows and says. It is drawn again only when this changed. [file]: the path of a page from a file. */
internal data class TabSeen(
  val title: String, val address: String, val file: String?, val mark: ThreadMark?, val agent: String, val user: Boolean,
  val userOnly: Boolean = false, val noThread: Boolean = false,
)

private const val TIP_ADDRESS = 80

/** The tab under the pointer: its page, the address, the thread with its badge, and who has the tab. */
internal fun browserTabTip(seen: TabSeen, dark: Boolean): HtmlChunk {
  fun hex(rgb: Int) = "#%06x".format(rgb and 0xFFFFFF)
  fun KitColor.said() = "color:${hex(of(dark))}"
  val address = fitAddress(addressText(seen.address, seen.file), TIP_ADDRESS) { it.length }.let { it.before + it.strong + it.after }
  val badge = seen.mark?.tab?.let {
    HtmlChunk.span("background-color:${hex(it.ground.argb(dark).toInt())};color:${hex(it.ink.argb(dark).toInt())};font-weight:bold").addText(" ${it.letter} ")
  }
  val lines = listOfNotNull(
    HtmlChunk.text(seen.title).bold(),
    address.takeIf { it.isNotEmpty() }?.let { HtmlChunk.span(KitColor.InkMuted.said()).addText(it) },
    seen.mark?.let { HtmlChunk.fragment(badge ?: HtmlChunk.empty(), HtmlChunk.text((if (badge == null) "" else " ") + it.name)) } ?: HtmlChunk.text(browserWord("thread.none")),
    when {
      seen.noThread -> null
      seen.user && seen.userOnly -> HtmlChunk.text(browserWord("control.onlyYou"))
      seen.user -> HtmlChunk.text(browserWord("control.user"))
      seen.mark?.works == true -> HtmlChunk.span(KitColor.Success.said()).addText(browserWord("control.works", seen.agent))
      else -> null
    },
  )
  return HtmlChunk.fragment(*lines.flatMapIndexed { index, line -> if (index == 0) listOf(line) else listOf(HtmlChunk.br(), line) }.toTypedArray())
}

/** The thread of the tab, after the address: its badge, and its name when the bar has room. A press goes there. */
internal class ThreadButton(font: Font, press: () -> Unit) : JButton() {
  private var mark: ThreadMark? = null
  /** What stands under the pointer, as plain words. */
  var tip: String = ""
    private set
  /** The badge alone. */
  var short = false
    set(value) {
      if (field == value) return
      field = value
      invalidate()
    }
  private val words: String get() = mark?.name ?: browserWord("thread.none")
  private val image: Icon get() = mark?.let { it.tab?.let(::ThreadTabIcon) } ?: BrowserIcons.of("thread")

  init {
    this.font = font
    isOpaque = false
    isContentAreaFilled = false
    isFocusPainted = false
    isRolloverEnabled = true
    border = JBUI.Borders.empty()
    addActionListener { press() }
  }

  fun show(next: ThreadMark?, agent: String, noThread: Boolean = false) {
    mark = next
    isEnabled = next != null
    isFocusable = next != null
    tip = threadMarkTip(next, agent, noThread)
    // A tooltip is markup: a title with tags stays what it is.
    toolTipText = HtmlChunk.text(tip).wrapWith("html").toString()
    getAccessibleContext().accessibleName = threadMarkSaid(next, agent, noThread)
    getAccessibleContext().accessibleDescription = tip
    revalidate()
    repaint()
  }

  /** The look is drawn here, as that of the other parts of the bar. */
  override fun updateUI() = setUI(javax.swing.plaf.basic.BasicButtonUI())

  private val side: Int get() = KitSwing.space(KitSpace.s1_5 + 1)
  private val gap: Int get() = KitSwing.space(KitSpace.s1_5)

  override fun getPreferredSize(): Dimension {
    val wide = 2 * side + image.iconWidth + if (short) 0 else gap + getFontMetrics(font).stringWidth(words)
    return Dimension(minOf(wide, KitSwing.space(WIDEST)), maxOf(KitSwing.space(KitSpace.s6), getFontMetrics(font).height + KitSwing.space(KitSpace.s1)))
  }

  override fun getMinimumSize(): Dimension = preferredSize

  /** The words as they are drawn with [metrics]: all of them when the button has the width that it asked for, whatever the scale of the screen makes of their width. */
  fun drawn(metrics: FontMetrics): String {
    val room = width - 2 * side - image.iconWidth - gap
    if (getFontMetrics(font).stringWidth(words) <= room) return words
    val none = Rectangle()
    return SwingUtilities.layoutCompoundLabel(metrics, words, null, 0, SwingUtilities.LEFT, 0, SwingUtilities.LEFT, Rectangle(0, 0, room, height), none, Rectangle(), 0)
  }

  /** The control of the bar in the height that this got: the parts of the bar stand in the middle of it. */
  private val top: Int get() = (height - KitSwing.space(BAR_CONTROL)) / 2

  /** Where the words stand: on the line of the address. */
  fun line(metrics: FontMetrics): Int = top + KitSwing.space(KitSpace.s0_5) + (KitSwing.space(BAR_CONTROL - 2 * KitSpace.s0_5) - metrics.height) / 2 + metrics.ascent

  override fun paintComponent(g: Graphics) {
    val copy = g.create() as Graphics2D
    try {
      com.intellij.util.ui.GraphicsUtil.setupAntialiasing(copy)
      copy.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      copy.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
      val high = minOf(height, preferredSize.height)
      val top = top + (KitSwing.space(BAR_CONTROL) - high) / 2
      val over = isEnabled && (model.isRollover || model.isPressed)
      val other = mark?.other == true
      val stroke = KitSwing.space(if (isFocusOwner) 2 else 1).toDouble()
      val arc = KitSwing.space(KitRadius.control) * 2.0
      val edge = RoundRectangle2D.Double(stroke / 2, top + stroke / 2, width - stroke, high - stroke, arc, arc)
      if (over) {
        copy.color = KitSwing.color(KitColor.SurfaceControl)
        copy.fill(edge)
      }
      if (isFocusOwner || other) {
        copy.color = KitSwing.color(if (isFocusOwner) KitColor.FocusRing else KitColor.BorderStrong)
        copy.stroke = BasicStroke(stroke.toFloat())
        copy.draw(edge)
      }
      val icon = image
      icon.paintIcon(this, copy, side, top + (high - icon.iconHeight) / 2)
      if (short) return
      copy.font = font
      copy.color = KitSwing.color(if (mark == null) KitColor.InkSubtle else if (over || other) KitColor.Ink else KitColor.InkMuted)
      copy.drawString(drawn(copy.fontMetrics), side + icon.iconWidth + gap, line(copy.fontMetrics))
    }
    finally {
      copy.dispose()
    }
  }

  private companion object {
    const val WIDEST = 168
  }
}

/** The globe of a browser tab, 16 px. While the agent works in the tab it has the dot of a thread's tab, in the same place, with a clear gap around it. */
internal class WebTabIcon(private val works: Boolean, private val dark: () -> Boolean = { !JBColor.isBright() }) : Icon {
  override fun getIconWidth(): Int = JBUI.scale(SIZE)
  override fun getIconHeight(): Int = JBUI.scale(SIZE)

  override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
    val copy = g.create() as Graphics2D
    try {
      copy.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      copy.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
      copy.composite = AlphaComposite.SrcOver
      copy.translate(x, y)
      val scale = iconWidth.toDouble() / SIZE
      copy.scale(scale, scale)
      val lines = Area(BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(GLOBE))
      val left = SIZE - DOT
      if (works) lines.subtract(Area(Ellipse2D.Double(left - GAP, -GAP, DOT + 2 * GAP, DOT + 2 * GAP)))
      copy.color = Color(KitColor.InkMuted.of(dark()))
      copy.fill(lines)
      if (works) {
        copy.color = Color(KitColor.Success.of(dark()))
        copy.fill(Ellipse2D.Double(left, 0.0, DOT, DOT))
      }
    }
    finally {
      copy.dispose()
    }
  }

  override fun equals(other: Any?): Boolean = other is WebTabIcon && other.works == works
  override fun hashCode(): Int = works.hashCode()

  private companion object {
    const val SIZE = 16
    const val DOT = 6.0
    const val GAP = 1.0
    /** The globe of the board. */
    val GLOBE = Path2D.Double().apply {
      append(Ellipse2D.Double(2.5, 2.5, 11.0, 11.0), false)
      moveTo(2.5, 8.0)
      lineTo(13.5, 8.0)
      for (way in listOf(1, -1)) {
        moveTo(8.0, 2.5)
        curveTo(8 + way * 3.2, 5.8, 8 + way * 3.2, 10.2, 8.0, 13.5)
      }
    }
  }
}

/** Gives the tab of a page, its entry in the tab list and in the recent files its globe. */
internal class BrowserTabIconProvider : FileIconProvider {
  override fun getIcon(file: VirtualFile, flags: Int, project: Project?): Icon? = (file as? BrowserTabFile)?.let { WebTabIcon(it.seen?.mark?.works == true) }
}
