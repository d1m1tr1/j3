package j3.ui.web

import j3.ui.web.BrowserAct.*

/** What a row of a menu of the browser does. */
internal enum class BrowserAct {
  BACK, FORWARD, NEW_TAB, RELOAD, COPY_ADDRESS, COPY_PATH, SYSTEM_BROWSER, BOOKMARK, UNBOOKMARK, BOOKMARKS, HISTORY, FIND, ZOOM,
  COPY_SHOT, ADD_SHOT, TOOLS, CLEAR_DATA, CLOSE, LINK_TAB, LINK_SYSTEM, COPY_LINK, ADD_LINK, PICTURE_TAB, SAVE_PICTURE, COPY_PICTURE, COPY_PICTURE_ADDRESS, ADD_PICTURE,
  COPY, ADD_TEXT, SEARCH_WEB, CUT, PASTE, SELECT_ALL, GO_TO_THREAD, CLOSE_THREAD_TABS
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

internal val ZOOM_STEPS = listOf(50, 67, 75, 80, 90, 100, 110, 125, 150, 200, 300)

/** The zoom after [now]: the next step up or down by the sign of [delta], and 100 for none. */
internal fun zoomAfter(now: Int, delta: Int): Int = when {
  delta > 0 -> ZOOM_STEPS.firstOrNull { it > now } ?: ZOOM_STEPS.last()
  delta < 0 -> ZOOM_STEPS.lastOrNull { it < now } ?: ZOOM_STEPS.first()
  else -> 100
}
