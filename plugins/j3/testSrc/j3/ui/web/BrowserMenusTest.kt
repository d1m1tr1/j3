package j3.ui.web

import j3.ui.web.BrowserAct.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The rows of the browser's menus (#94): what is there in which place, and what can be pressed. */
class BrowserMenusTest {
  private val page = BrowserState("https://tern.example/coats", back = true)
  private fun facts(
    state: BrowserState = page, file: Boolean = false, privateTab: Boolean = false, width: Int = 672, bookmarked: Boolean? = false, takesMessages: Boolean = true, shots: Boolean = true,
  ) = MenuFacts(state, file, privateTab, barParts(width), bookmarked, takesMessages, shots, hasBookmarks = true, hasHistory = true)

  private fun List<List<BrowserRow>>.acts() = map { group -> group.map { it.act } }
  private fun List<List<BrowserRow>>.row(act: BrowserAct) = flatten().single { it.act == act }

  @Test
  fun `the rows and their order in a tab of the user, an agent's tab, a page of a file and a new tab`() {
    val own = listOf(
      listOf(NEW_TAB, RELOAD), listOf(COPY_ADDRESS, SYSTEM_BROWSER), listOf(BOOKMARK, BOOKMARKS, HISTORY), listOf(FIND, ZOOM), listOf(COPY_SHOT, ADD_SHOT),
      listOf(TOOLS, CLEAR_DATA), listOf(CLOSE),
    )
    assertEquals(own, browserMenu(facts()).acts())
    assertEquals(UNBOOKMARK, browserMenu(facts(bookmarked = true))[2][0].act)
    val agents = listOf(
      listOf(BACK, FORWARD, NEW_TAB, RELOAD), listOf(COPY_ADDRESS, SYSTEM_BROWSER), listOf(FIND, ZOOM), listOf(COPY_SHOT, ADD_SHOT), listOf(TOOLS), listOf(CLOSE),
    )
    assertEquals(agents, browserMenu(facts(privateTab = true, width = 339)).acts())
    val file = browserMenu(facts(file = true, privateTab = true))
    assertEquals(listOf(COPY_PATH, SYSTEM_BROWSER), file.acts()[1])
    assertFalse(file.row(SYSTEM_BROWSER).enabled)
    assertTrue(file.row(COPY_PATH).enabled)
    val fresh = browserMenu(facts(BrowserState(), bookmarked = null))
    assertEquals(listOf(BOOKMARKS, HISTORY), fresh.acts()[2])
    assertEquals(setOf(RELOAD, COPY_ADDRESS, SYSTEM_BROWSER, FIND, COPY_SHOT, ADD_SHOT), fresh.flatten().filter { !it.enabled }.map { it.act }.toSet())
    assertEquals(own - setOf(own[4]), browserMenu(facts(shots = false)).acts(), "no picture can be made")
  }

  @Test
  fun `Back and Forward only when the bar has no room`() {
    for ((width, there) in listOf(672 to false, 340 to false, 339 to true, 256 to true)) {
      assertEquals(there, browserMenu(facts(width = width)).flatten().any { it.act == BACK }, "$width")
    }
    val narrow = browserMenu(facts(width = 256))
    assertTrue(narrow.row(BACK).enabled)
    assertFalse(narrow.row(FORWARD).enabled)
  }

  @Test
  fun `the words and the keys are the board's`() {
    val rows = browserMenu(facts(width = 256)).flatten()
    assertEquals(
      listOf("Back", "Forward", "New tab", "Reload", "Copy address", "Open in system browser", "Bookmark this page", "Bookmarks", "History", "Find on page…", "Zoom", "Copy screenshot",
             "Add screenshot to message", "Developer tools", "Clear browsing data…", "Close tab"), rows.map { it.words })
    assertEquals(mapOf(RELOAD to "⌘R", FIND to "⌘F", CLOSE to "⌘W"), rows.filter { it.key.isNotEmpty() }.associate { it.act to it.key })
    assertEquals("Remove bookmark", browserMenu(facts(bookmarked = true)).row(UNBOOKMARK).words)
    assertEquals("Copy path", browserMenu(facts(file = true)).row(COPY_PATH).words)
  }

  @Test
  fun `a thread that takes no messages and a page that is not there dim what needs them`() {
    val closed = browserMenu(facts(takesMessages = false))
    assertFalse(closed.row(ADD_SHOT).enabled)
    assertEquals("This thread takes no messages.", closed.row(ADD_SHOT).tip)
    assertTrue(closed.row(COPY_SHOT).enabled)
    val down = browserMenu(facts(page.copy(unavailable = true)))
    assertFalse(down.row(COPY_SHOT).enabled || down.row(ADD_SHOT).enabled)
    assertTrue(down.row(RELOAD).enabled && down.row(COPY_ADDRESS).enabled)
  }

  @Test
  fun `every row has an icon of the repository, light and dark`() {
    val rows = listOf(facts(width = 256), facts(bookmarked = true), facts(file = true)).flatMap { browserMenu(it).flatten() }
    for (row in rows) for (name in listOf("${row.icon}.svg", "${row.icon}_dark.svg")) {
      assertNotNull(javaClass.getResource("/icons/j3/browser/$name"), "${row.act} $name")
    }
  }

  @Test
  fun `zoom goes in fixed steps and stops at the ends`() {
    assertEquals(110, zoomAfter(100, 1))
    assertEquals(125, zoomAfter(110, 1))
    assertEquals(90, zoomAfter(100, -1))
    assertEquals(300, zoomAfter(300, 1))
    assertEquals(50, zoomAfter(50, -1))
    for (now in ZOOM_STEPS + 137) assertEquals(100, zoomAfter(now, 0))
    assertEquals(150, zoomAfter(137, 1))
    assertEquals(125, zoomAfter(137, -1))
    assertEquals(ZOOM_STEPS, generateSequence(50) { zoomAfter(it, 1).takeIf { next -> next != it } }.toList())
  }
}
