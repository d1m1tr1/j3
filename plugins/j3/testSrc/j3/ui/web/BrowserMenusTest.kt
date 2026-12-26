package j3.ui.web

import j3.browser.WebEdit
import j3.browser.WebSpot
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
      listOf(NEW_TAB, RELOAD), listOf(COPY_ADDRESS, SYSTEM_BROWSER), listOf(PAGE_SIZE), listOf(BOOKMARK, BOOKMARKS, HISTORY), listOf(FIND, ZOOM), listOf(COPY_SHOT, ADD_SHOT),
      listOf(TOOLS, CLEAR_DATA), listOf(CLOSE),
    )
    assertEquals(own, browserMenu(facts()).acts())
    assertEquals(UNBOOKMARK, browserMenu(facts(bookmarked = true))[3][0].act)
    val agents = listOf(
      listOf(BACK, FORWARD, NEW_TAB, RELOAD), listOf(COPY_ADDRESS, SYSTEM_BROWSER), listOf(PAGE_SIZE), listOf(FIND, ZOOM), listOf(COPY_SHOT, ADD_SHOT), listOf(TOOLS), listOf(CLOSE),
    )
    assertEquals(agents, browserMenu(facts(privateTab = true, width = 339)).acts())
    val file = browserMenu(facts(file = true, privateTab = true))
    assertEquals(listOf(COPY_PATH, SYSTEM_BROWSER), file.acts()[1])
    assertFalse(file.row(SYSTEM_BROWSER).enabled)
    assertTrue(file.row(COPY_PATH).enabled)
    val fresh = browserMenu(facts(BrowserState(), bookmarked = null))
    assertEquals(listOf(BOOKMARKS, HISTORY), fresh.acts()[3])
    assertEquals(setOf(RELOAD, COPY_ADDRESS, SYSTEM_BROWSER, FIND, COPY_SHOT, ADD_SHOT), fresh.flatten().filter { !it.enabled }.map { it.act }.toSet())
    assertEquals(own - setOf(own[5]), browserMenu(facts(shots = false)).acts(), "no picture can be made")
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
      listOf("Back", "Forward", "New tab", "Reload", "Copy address", "Open in system browser", "Page size", "Bookmark this page", "Bookmarks", "History", "Find on page…", "Zoom", "Copy screenshot",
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

  private fun spot(link: String? = null, picture: String? = null, hasPicture: Boolean = picture != null, selection: String = "", field: Boolean = false, can: Set<WebEdit> = emptySet()) =
    WebSpot(10, 10, link, picture, hasPicture, selection, field, can, document = 1, id = 1)
  private val link = "https://tern.example/other"
  private val picture = "https://tern.example/coat.png"

  @Test
  fun `the rows for the page, a link, a picture, a picture in a link, a text and a field`() {
    val links = listOf(listOf(LINK_TAB, LINK_SYSTEM), listOf(COPY_LINK, ADD_LINK))
    val pictures = listOf(listOf(PICTURE_TAB, SAVE_PICTURE), listOf(COPY_PICTURE, COPY_PICTURE_ADDRESS, ADD_PICTURE))
    val tools = listOf(TOOLS)
    val field = listOf(listOf(CUT, COPY, PASTE), listOf(SELECT_ALL), tools)
    fun acts(spot: WebSpot, facts: MenuFacts = facts()) = pageMenu(spot, facts).acts()
    assertEquals(listOf(listOf(BACK, FORWARD, RELOAD), listOf(COPY_ADDRESS, SYSTEM_BROWSER), listOf(ADD_SHOT), listOf(FIND, TOOLS)), acts(spot()))
    assertEquals(listOf(COPY_PATH, SYSTEM_BROWSER), acts(spot(), facts(file = true))[1])
    assertEquals(links + listOf(tools), acts(spot(link = link)))
    // A right click selects the word under it.
    assertEquals(links + listOf(tools), acts(spot(link = link, selection = "other")))
    assertEquals(pictures + listOf(tools), acts(spot(picture = picture)))
    assertEquals(links + pictures + listOf(tools), acts(spot(link = link, picture = picture)))
    assertEquals(listOf(listOf(COPY, ADD_TEXT), listOf(SEARCH_WEB), tools), acts(spot(selection = "winter coats")))
    assertEquals(field, acts(spot(field = true)))
    assertEquals(field, acts(spot(field = true, selection = "words")), "a field offers no message")
    assertEquals(4, acts(spot(selection = " \n ")).size, "blanks are no text")
  }

  @Test
  fun `a picture without an address of the web has no row that opens or copies the address`() {
    // A javascript, data or blob address comes as none.
    assertEquals(listOf(listOf(COPY_PICTURE, ADD_PICTURE), listOf(TOOLS)), pageMenu(spot(hasPicture = true), facts()).acts())
    // One that cannot be cut out, as in a frame of another site.
    assertEquals(listOf(listOf(PICTURE_TAB, SAVE_PICTURE), listOf(COPY_PICTURE_ADDRESS), listOf(TOOLS)), pageMenu(spot(picture = picture, hasPicture = false), facts()).acts())
  }

  @Test
  fun `Cut and Copy follow what the page allows`() {
    fun on(can: Set<WebEdit>) = pageMenu(spot(field = true, can = can), facts()).flatten().filter { it.enabled }.map { it.act }
    assertEquals(listOf(CUT, COPY, PASTE, SELECT_ALL, TOOLS), on(WebEdit.entries.toSet()))
    assertEquals(listOf(PASTE, SELECT_ALL, TOOLS), on(setOf(WebEdit.PASTE, WebEdit.SELECT_ALL)), "a password")
  }

  @Test
  fun `what goes to the message is off for a thread that takes none`() {
    for ((spot, act) in listOf(spot() to ADD_SHOT, spot(link = link) to ADD_LINK, spot(picture = picture) to ADD_PICTURE, spot(selection = "x") to ADD_TEXT)) {
      assertTrue(pageMenu(spot, facts()).row(act).enabled)
      val row = pageMenu(spot, facts(takesMessages = false)).row(act)
      assertFalse(row.enabled)
      assertEquals("This thread takes no messages.", row.tip)
    }
  }

  @Test
  fun `the words of a right click are the board's`() {
    fun words(spot: WebSpot) = pageMenu(spot, facts()).flatten().map { it.words }
    assertEquals(
      listOf("Open link in new tab", "Open link in system browser", "Copy link address", "Add link to message", "Open picture in new tab", "Save picture…", "Copy picture", "Copy picture address",
             "Add picture to message", "Developer tools"), words(spot(link = link, picture = picture)))
    assertEquals(listOf("Copy", "Add to message", "Search the web for “winter coats”", "Developer tools"), words(spot(selection = "winter\n  coats")))
    assertEquals(listOf("Cut", "Copy", "Paste", "Select all", "Developer tools"), words(spot(field = true)))
    val long = pageMenu(spot(selection = "a line\nthat is far too long for a menu \u202Eabc"), facts()).row(SEARCH_WEB).words
    assertEquals("Search the web for “a line that is far too l…”", long)
    assertEquals(listOf("⌘X", "⌘C", "⌘V", "⌘A", ""), pageMenu(spot(field = true), facts()).flatten().map { it.key })
  }

  @Test
  fun `a search is always a search`() {
    assertEquals("https://www.google.com/search?q=example.com", browserSearch("example.com"))
    assertEquals("https://www.google.com/search?q=two+%26+three", browserSearch(" two &\n three "))
    assertTrue(browserSearch("ї".repeat(5000)).length <= 8192)
    assertEquals(browserSearch("two & three"), browserAddress("two & three"))
  }

  @Test
  fun `every row has an icon of the repository, light and dark`() {
    val rows = listOf(facts(width = 256), facts(bookmarked = true), facts(file = true)).flatMap { browserMenu(it).flatten() } +
               listOf(spot(), spot(link = link, picture = picture), spot(selection = "x"), spot(field = true)).flatMap { pageMenu(it, facts()).flatten() }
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
