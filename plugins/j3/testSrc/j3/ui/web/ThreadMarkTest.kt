package j3.ui.web

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.ui.StateTone
import j3.ui.chat.threadOfTab
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.image.BufferedImage

/** The thread of a browser tab (#94, B6). */
class ThreadMarkTest {
  private val idle = J3Thread("t", "Round the cart totals", "/x", "claude", null, ThreadState.IDLE, null, 0, 0)
  private val turn = idle.copy(state = ThreadState.WORKING, turnStartedAt = 7)

  @Test
  fun `the thread that is open, another one, none selected, a deleted one`() {
    val open = threadMark(idle, "t", works = false)!!
    assertEquals(listOf("t", "Round the cart totals", false, false), listOf(open.threadId, open.name, open.other, open.works))
    assertNull(open.tab!!.tone, "the badge has no dot for the state of the thread")
    assertTrue(threadMark(idle, "u", false)!!.other)
    assertTrue(threadMark(idle, null, false)!!.other)
    assertNull(threadMark(null, "t", true))
    assertEquals(StateTone.GREEN, threadMark(turn, "t", true)!!.tab!!.tone)
    assertNull(threadMark(turn, "t", false)!!.tab!!.tone, "it works, but not in this tab")
    assertEquals("Thread", threadMark(idle.copy(title = " "), "t", false)!!.name)
    assertEquals("a  b", threadMark(idle.copy(title = "a‮\nb"), "t", false)!!.name)
    assertNull(threadMark(idle.copy(agentId = ""), "t", false)!!.tab, "a draft without an agent has no badge")
  }

  @Test
  fun `the name follows a rename, the badge a change of agent`() {
    val before = threadMark(idle, "t", false)!!
    assertEquals("Totals", threadMark(idle.copy(title = "Totals"), "t", false)!!.name)
    assertNotEquals(before.tab, threadMark(idle.copy(agentId = "codex"), "t", false)!!.tab)
  }

  @Test
  fun `works only for the turn that runs`() {
    assertTrue(worksHere(BrowserControl.AGENT, 7, turn))
    assertFalse(worksHere(BrowserControl.AGENT, 6, turn), "an older turn")
    assertFalse(worksHere(BrowserControl.AGENT, null, turn))
    assertFalse(worksHere(BrowserControl.AGENT, null, idle), "no turn, and none noted")
    assertFalse(worksHere(BrowserControl.AGENT, 7, turn.copy(state = ThreadState.WAITING)), "it waits for the user")
    assertFalse(worksHere(BrowserControl.USER, 7, turn))
    assertFalse(worksHere(BrowserControl.NONE, 7, turn))
    assertFalse(worksHere(BrowserControl.AGENT, 7, null))
  }

  @Test
  fun `what the pointer and the screen reader say`() {
    fun said(mark: ThreadMark?) = threadMarkTip(mark, "Claude Code") to threadMarkSaid(mark, "Claude Code")
    assertEquals("Go to Round the cart totals" to "Thread Round the cart totals", said(threadMark(idle, "t", false)))
    assertEquals("Another thread. Go to Round the cart totals" to "Another thread, Round the cart totals", said(threadMark(idle, "u", false)))
    assertEquals("Claude Code works in this tab. Go to Round the cart totals" to "Thread Round the cart totals, Claude Code works in this tab", said(threadMark(turn, "t", true)))
    assertEquals("Another thread. Claude Code works in this tab. Go to Round the cart totals" to "Another thread, Round the cart totals, Claude Code works in this tab", said(threadMark(turn, "u", true)))
    assertEquals("The thread of this tab was deleted" to "The thread of this tab was deleted", said(null))
    assertEquals("Winter coats, thread Round the cart totals", tabSaid("Winter coats", threadMark(idle, "t", false)))
    assertEquals("Winter coats, The thread of this tab was deleted", tabSaid("Winter coats", null))
  }

  private fun tip(mark: ThreadMark?, user: Boolean = false, title: String = "Winter coats", address: String = "http://localhost:5173/shop") =
    browserTabTip(TabSeen(title, address, null, mark, "Claude Code", user), dark = false).toString()

  @Test
  fun `the tab under the pointer has the page, the address, the thread and who has it`() {
    val works = tip(threadMark(turn, "t", true))
    for (part in listOf("Winter coats", "localhost:5173/shop", "Round the cart totals", "Claude Code works in this tab")) assertTrue(part in works, "$part in $works")
    assertFalse("http://" in works)
    val calm = tip(threadMark(idle, "t", false))
    assertFalse("in this tab" in calm || "control" in calm, calm)
    assertTrue("You control this tab" in tip(threadMark(idle, "t", false), user = true))
    assertTrue("No thread" in tip(null))
    assertTrue(tip(null, address = "http://localhost:5173/" + "x".repeat(4000)).length < 1000)
  }

  @Test
  fun `the tooltip escapes a title with tags, and a page from a file has its path`() {
    val tags = tip(threadMark(idle.copy(title = "<b>thread</b>"), "t", false), title = "<img src=x>")
    assertFalse("<img" in tags || "<b>thread" in tags, tags)
    assertTrue("&lt;img src=x&gt;" in tags)
    val file = browserTabTip(TabSeen("cart", "https://0f.j3-local.invalid/docs/cart.html", "docs/cart.html", null, "Claude Code", false), dark = false).toString()
    assertTrue("docs/cart.html" in file)
    assertFalse("invalid" in file)
  }

  @Test
  fun `the colour line is that of the thread, for its own tab and for its browser tabs`() {
    assertEquals("t", threadOfTab(BrowserTabFile("t", false, "")))
    assertEquals("u", threadOfTab(j3.ui.chat.ThreadVirtualFile("u")))
    assertNull(threadOfTab(com.intellij.testFramework.LightVirtualFile("a.txt")))
    assertNull(threadOfTab(null))
  }

  private fun globe(works: Boolean, dark: Boolean = false) = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB).also { image ->
    val g = image.createGraphics()
    WebTabIcon(works) { dark }.paintIcon(null, g, 0, 0)
    g.dispose()
  }

  @Test
  fun `the globe has the dot of a thread's tab, with a clear gap around it`() {
    val calm = globe(false)
    val works = globe(true)
    fun green(image: BufferedImage) = (0 until 16).flatMap { x -> (0 until 16).map { y -> x to y } }.filter { (x, y) -> Color(image.getRGB(x, y), true).let { it.alpha == 255 && it.green > it.red + 40 && it.green > it.blue + 40 } }
    assertTrue(green(calm).isEmpty())
    val dot = green(works)
    assertTrue(dot.isNotEmpty() && dot.all { (x, y) -> x >= 10 && y < 6 }, "$dot")
    fun alpha(image: BufferedImage) = Color(image.getRGB(9, 2), true).alpha
    assertTrue(alpha(calm) > 100 && alpha(works) < 50, "a line of the globe ends before the dot: ${alpha(calm)}, ${alpha(works)}")
    assertNotEquals(WebTabIcon(true), WebTabIcon(false))
    assertEquals(WebTabIcon(true), WebTabIcon(true))
    assertEquals(16 to 16, WebTabIcon(true).let { it.iconWidth to it.iconHeight })
  }
}
