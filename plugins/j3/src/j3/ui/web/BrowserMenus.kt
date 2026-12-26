package j3.ui.web

import j3.browser.WebEdit
import j3.browser.WebSpot
import j3.ui.web.BrowserAct.*

/** What a row of a menu of the browser does. */
internal enum class BrowserAct {
  BACK, FORWARD, NEW_TAB, RELOAD, COPY_ADDRESS, COPY_PATH, SYSTEM_BROWSER, PAGE_SIZE, BOOKMARK, UNBOOKMARK, BOOKMARKS, HISTORY, FIND, ZOOM,
  COPY_SHOT, ADD_SHOT, TOOLS, CLEAR_DATA, CLOSE, LINK_TAB, LINK_SYSTEM, COPY_LINK, ADD_LINK, PICTURE_TAB, SAVE_PICTURE, COPY_PICTURE, COPY_PICTURE_ADDRESS, ADD_PICTURE,
  COPY, ADD_TEXT, SEARCH_WEB, CUT, PASTE, SELECT_ALL
}

/** One row: [icon] is a name of `icons/j3/browser`, [key] the shortcut that does the same, [tip] why it is off. */
internal data class BrowserRow(val act: BrowserAct, val words: String, val icon: String, val key: String = "", val enabled: Boolean = true, val tip: String? = null)

/**
 * What the rows depend on. [bookmarked]: whether the page is; null when it cannot be. [takesMessages]: whether the thread of
 * the tab does. [shots]: whether a picture of the page can be made.
 */
internal data class MenuFacts(
  val state: BrowserState, val file: Boolean, val privateTab: Boolean, val parts: Set<BarPart>, val bookmarked: Boolean?, val takesMessages: Boolean, val shots: Boolean,
  val hasBookmarks: Boolean = false, val hasHistory: Boolean = false,
)

/** The rows behind the three dots, in the groups of B4. */
internal fun browserMenu(facts: MenuFacts): List<List<BrowserRow>> = with(facts) {
  val bar = BarPart.BACK in parts
  listOf(
    (if (bar) emptyList() else ways(this)) + row(NEW_TAB, "menu.new", "plus") + reload(this),
    address(this),
    listOf(row(PAGE_SIZE, "menu.size", "phone")),
    if (privateTab) emptyList() else listOfNotNull(
      bookmarked?.let { if (it) row(UNBOOKMARK, "menu.unbookmark", "bookmark") else row(BOOKMARK, "menu.bookmark", "bookmark") },
      row(BOOKMARKS, "menu.bookmarks", "bookmarks", on = hasBookmarks), row(HISTORY, "menu.history", "history", on = hasHistory)),
    listOf(find(this), row(ZOOM, "menu.zoom", "zoom")),
    if (!shots) emptyList() else listOf(row(COPY_SHOT, "menu.shot.copy", "screenshot", on = there(this)), addShot(this)),
    listOf(row(TOOLS, "tools", "tools")) + if (privateTab) emptyList() else listOf(row(CLEAR_DATA, "menu.clear", "trash")),
    listOf(row(CLOSE, "menu.close", "stop", "⌘W")),
  ).filter { it.isNotEmpty() }
}

private fun row(act: BrowserAct, words: String, icon: String, key: String = "", on: Boolean = true) = BrowserRow(act, browserWord(words), icon, key, on)

/** Whether a page is there that can be looked at. */
private fun there(facts: MenuFacts) = facts.state.address.isNotBlank() && facts.state.loaded && !facts.state.unavailable

private fun ways(facts: MenuFacts) = listOf(row(BACK, "menu.back", "back", on = facts.state.back), row(FORWARD, "menu.forward", "forward", on = facts.state.forward))
private fun reload(facts: MenuFacts) = row(RELOAD, "menu.reload", "reload", "⌘R", on = facts.state.address.isNotBlank())
private fun find(facts: MenuFacts) = row(FIND, "menu.find", "search", "⌘F", on = there(facts))

private fun address(facts: MenuFacts): List<BrowserRow> {
  val on = facts.state.address.isNotBlank()
  val copy = if (facts.file) row(COPY_PATH, "menu.copy.path", "copy", on = on) else row(COPY_ADDRESS, "menu.copy.address", "copy", on = on)
  return listOf(copy, row(SYSTEM_BROWSER, "open.system", "system", on = on && !facts.file))
}

/** [row] for something that goes to the message of the thread: off, with the reason, when the thread takes none. */
private fun forMessage(facts: MenuFacts, row: BrowserRow) = if (facts.takesMessages) row else row.copy(enabled = false, tip = browserWord("messages.none"))

private fun addShot(facts: MenuFacts) = forMessage(facts, row(ADD_SHOT, "menu.shot.add", "add-message", on = there(facts)))

/** The rows of a right click on [spot], in the groups of B5. */
internal fun pageMenu(spot: WebSpot, facts: MenuFacts): List<List<BrowserRow>> {
  val picture = spot.picture != null || spot.hasPicture
  val rows = when {
    spot.field -> listOf(listOf(edit(spot, WebEdit.CUT), edit(spot, WebEdit.COPY), edit(spot, WebEdit.PASTE)), listOf(edit(spot, WebEdit.SELECT_ALL)))
    // Before the selection: a right click selects the word under it, also that of a link.
    spot.link != null || picture -> (if (spot.link == null) emptyList() else listOf(
      listOf(row(LINK_TAB, "menu.link.tab", "plus"), row(LINK_SYSTEM, "menu.link.system", "system")),
      listOf(row(COPY_LINK, "menu.link.copy", "copy"), forMessage(facts, row(ADD_LINK, "menu.link.add", "add-message"))),
    )) + if (!picture) emptyList() else listOf(
      if (spot.picture == null) emptyList() else listOf(row(PICTURE_TAB, "menu.picture.tab", "plus"), row(SAVE_PICTURE, "menu.picture.save", "save")),
      listOfNotNull(
        row(COPY_PICTURE, "menu.picture.copy", "copy").takeIf { spot.hasPicture }, row(COPY_PICTURE_ADDRESS, "menu.picture.address", "link").takeIf { spot.picture != null },
        forMessage(facts, row(ADD_PICTURE, "menu.picture.add", "add-message")).takeIf { spot.hasPicture }),
    )
    spot.selection.isNotBlank() -> listOf(
      listOf(edit(spot, WebEdit.COPY), forMessage(facts, row(ADD_TEXT, "menu.text.add", "add-message"))),
      listOf(BrowserRow(SEARCH_WEB, browserWord("menu.search", searchLabel(spot.selection)), "search")))
    else -> listOf(ways(facts) + reload(facts), address(facts), if (facts.shots) listOf(addShot(facts)) else emptyList(), listOf(find(facts), row(TOOLS, "tools", "tools")))
  }
  val tools = if (rows.last().any { it.act == TOOLS }) emptyList() else listOf(listOf(row(TOOLS, "tools", "tools")))
  return (rows + tools).filter { it.isNotEmpty() }
}

private fun edit(spot: WebSpot, edit: WebEdit): BrowserRow = when (edit) {
  WebEdit.CUT -> row(CUT, "menu.cut", "cut", "⌘X", WebEdit.CUT in spot.can)
  // What is selected in the page itself can always be copied.
  WebEdit.COPY -> row(COPY, "menu.copy", "copy", "⌘C", !spot.field || WebEdit.COPY in spot.can)
  WebEdit.PASTE -> row(PASTE, "menu.paste", "paste", "⌘V", WebEdit.PASTE in spot.can)
  WebEdit.SELECT_ALL -> row(SELECT_ALL, "menu.all", "select-all", "⌘A", WebEdit.SELECT_ALL in spot.can)
}

/** [words] of a page on one plain line, and only the start of them. */
private fun searchLabel(words: String): String {
  val line = oneLine(words)
  return if (line.length <= SEARCH_LABEL) line else line.take(SEARCH_LABEL).dropLastWhile(Char::isHighSurrogate) + "…"
}

private const val SEARCH_LABEL = 24

/** [words] of a page without line ends, marks of direction and runs of blanks. */
internal fun oneLine(words: String): String = j3.threads.plainLine(words).trim().replace(Regex("\\s+"), " ")

internal val ZOOM_STEPS = listOf(50, 67, 75, 80, 90, 100, 110, 125, 150, 200, 300)

/** The zoom after [now]: the next step up or down by the sign of [delta], and 100 for none. */
internal fun zoomAfter(now: Int, delta: Int): Int = when {
  delta > 0 -> ZOOM_STEPS.firstOrNull { it > now } ?: ZOOM_STEPS.last()
  delta < 0 -> ZOOM_STEPS.lastOrNull { it < now } ?: ZOOM_STEPS.first()
  else -> 100
}
