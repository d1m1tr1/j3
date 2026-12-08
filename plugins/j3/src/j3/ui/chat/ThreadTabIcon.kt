package j3.ui.chat

import com.intellij.ide.FileIconProvider
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import j3.agents.AGENT_CATALOG
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSessions
import j3.settings.agentMark
import j3.threads.J3Thread
import j3.ui.J3Palette
import j3.ui.Shade
import j3.ui.StateTone
import j3.ui.ThreadStatus
import j3.ui.threadStatus
import java.awt.Color
import java.awt.Component
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.Icon

/**
 * What the editor tab of a thread shows in place of the lines icon: the agent's [letter] on its [ground] in the [ink],
 * and a dot of the [tone] for a thread that works, needs the user, or failed. A null [tone] draws no dot.
 */
data class TabMark(val letter: String, val ground: Shade, val ink: Shade, val tone: StateTone?)

/** The colours of the marks of the boards in the light theme, as (ground, letter), by the letter of the dark mark that j3 draws already. */
private val LIGHT_MARKS = mapOf(
  "C" to (0xF6E3D2 to 0x8A4A12),
  "X" to (0xDCEBF6 to 0x1F5F8A),
  "A" to (0xF5DDEF to 0x8A2A6E),
)
private val LIGHT_PLAIN = 0xE6E7EA to 0x4A4D54

/** The dot of a tab for a thread in [status]. It is the tone of the state word of the thread's row, and null where the row has none. */
fun tabDotTone(status: ThreadStatus): StateTone? = when (status) {
  ThreadStatus.WORKING -> StateTone.GREEN
  ThreadStatus.APPROVAL, ThreadStatus.QUESTION -> StateTone.AMBER
  ThreadStatus.FAILED, ThreadStatus.LIMITED -> StateTone.RED
  ThreadStatus.DONE_UNREAD, ThreadStatus.IDLE, ThreadStatus.SETTLED -> null
}

/**
 * The mark of the tab of a thread of the agent [agentId], named [agentName], in [state]. Null for a draft with no agent
 * picked yet: its tab keeps the lines icon. The letter and the dark colours are those of [agentMark]. A catalogue agent
 * keeps the colour of its mark in both themes.
 */
fun threadTabMark(agentId: String, agentName: String, state: ThreadStatus): TabMark? {
  if (agentId.isBlank()) return null
  val catalogued = if (agentId in setOf("claude", "codex", "antigravity")) null else AGENT_CATALOG.firstOrNull { it.id == agentId }?.let { j3.agents.catalogMark(it) }
  val mark = catalogued ?: agentMark(agentId, agentName)
  val ground = mark.back.toInt()
  val ink = mark.fore.toInt()
  val (lightGround, lightInk) = if (catalogued != null) ground to ink else LIGHT_MARKS[mark.letter].takeIf { agentId in setOf("claude", "codex", "antigravity") } ?: LIGHT_PLAIN
  return TabMark(mark.letter, Shade(lightGround, ground), Shade(lightInk, ink), tabDotTone(state))
}

/** The mark of the tab of [thread], from its agent and the state its row shows. */
fun tabMarkOf(thread: J3Thread): TabMark? =
  threadTabMark(thread.agentId, AgentDefinitions.byId(thread.agentId)?.name ?: thread.agentId, threadStatus(thread))

/**
 * The icon of [TabMark], 16 px: a rounded square with the letter. With a dot the square is 13 px at the bottom left, and
 * the 6 px state dot stands at the top right with a ring in the tab's ground.
 */
internal class ThreadTabIcon(
  private val mark: TabMark,
  private val dark: () -> Boolean = { !JBColor.isBright() },
  private val ring: () -> Color = { JBUI.CurrentTheme.DefaultTabs.background() },
) : Icon {
  override fun getIconWidth(): Int = JBUI.scale(SIZE)

  override fun getIconHeight(): Int = JBUI.scale(SIZE)

  private fun colour(shade: Shade): Color = Color(shade.argb(dark()).toInt())

  override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
      g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
      val size = iconWidth
      g2.clipRect(x, y, size, size)
      val tone = mark.tone
      // With a dot the mark is a smaller square at the bottom left and the dot stands beside the letter, not on it.
      val side = JBUI.scale(if (tone == null) SIZE else SMALL).toFloat()
      val top = y + size - side
      val arc = JBUI.scale(if (tone == null) CORNER.toFloat() else SMALL_CORNER) * 2
      g2.color = colour(mark.ground)
      g2.fill(java.awt.geom.RoundRectangle2D.Float(x.toFloat(), top, side, side, arc, arc))
      g2.font = JBFont.label().deriveFont(Font.BOLD, JBUI.scale(if (tone == null) LETTER else SMALL_LETTER).toFloat())
      g2.color = colour(mark.ink)
      // With a dot the letter sits a pixel low, so that it stays under the box of the dot's ring.
      val drop = if (tone == null) 0f else JBUI.scale(1f)
      val glyphs = g2.font.createGlyphVector(g2.fontRenderContext, mark.letter).visualBounds
      g2.drawString(mark.letter, (x + (side - glyphs.width.toFloat()) / 2 - glyphs.x.toFloat()), top + (side - glyphs.height.toFloat()) / 2 - glyphs.y.toFloat() + drop)
      val shade = when (tone) {
        StateTone.GREEN -> J3Palette.stateGreen
        StateTone.AMBER -> J3Palette.stateAmber
        StateTone.RED -> J3Palette.stateRed
        StateTone.DIM, StateTone.LINES, null -> return
      }
      val dot = JBUI.scale(DOT)
      val edge = JBUI.scale(RING)
      val left = (x + size).toFloat() - dot
      g2.color = ring()
      g2.fill(java.awt.geom.Ellipse2D.Float(left - edge, y - edge, dot + 2 * edge, dot + 2 * edge))
      g2.color = colour(shade)
      g2.fill(java.awt.geom.Ellipse2D.Float(left, y.toFloat(), dot, dot))
    }
    finally {
      g2.dispose()
    }
  }

  override fun equals(other: Any?): Boolean = other is ThreadTabIcon && other.mark == mark

  override fun hashCode(): Int = mark.hashCode()

  private companion object {
    const val SIZE = 16
    const val CORNER = 4
    const val LETTER = 10
    const val SMALL = 13
    const val SMALL_CORNER = 3.5f
    const val SMALL_LETTER = 7
    const val DOT = 6f
    const val RING = 1f
  }
}

/** Gives the tab of a thread, its entry in the tab list and in the recent files its agent's mark. A draft with no agent keeps the type's icon. */
internal class ThreadTabIconProvider : FileIconProvider {
  override fun getIcon(file: VirtualFile, flags: Int, project: Project?): Icon? {
    val thread = (file as? ThreadVirtualFile)?.let { ThreadSessions.getInstance().store.get(it.threadId) } ?: return null
    return tabMarkOf(thread)?.let { ThreadTabIcon(it) }
  }
}
