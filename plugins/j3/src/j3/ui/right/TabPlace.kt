package j3.ui.right

/**
 * What the look for a place needs of a tab that just opened, read on the UI thread: the [stamp] of its text, the
 * [text], whether the user typed in it or moved its caret since the open was asked ([touched]), and whether the tab
 * is [gone].
 */
internal class TabText(val stamp: () -> Long, val text: () -> String, val touched: () -> Boolean, val gone: () -> Boolean)

/** How the look for a place in a tab ended. */
internal sealed interface PlaceFound {
  /** The place stands on [line], counted from 1, of the text the tab holds: the caret goes there. */
  data class Put(val line: Int) : PlaceFound

  /** The user typed in the tab or moved its caret meanwhile: the tab is the user's, and nothing in it is moved. */
  data object Touched : PlaceFound

  /** The place is not in the text, or the text changed under every look: nothing is moved, and the caller says so. */
  data object NotFound : PlaceFound

  /** The tab closed meanwhile. */
  data object Gone : PlaceFound
}

/**
 * Finds a place in the text of [tab] with [place], which gives a line counted from 1 or null. A text that changed
 * while it was looked at is looked at again, [looks] times at most: a tab that just opened can take newer text from
 * the disk in that moment. A tab the user touched is left alone at once. Call on the UI thread; [place] leaves it.
 */
internal suspend fun findPlace(tab: TabText, looks: Int, place: suspend (String) -> Int?): PlaceFound {
  for (look in 1..looks) {
    if (tab.gone()) return PlaceFound.Gone
    if (tab.touched()) return PlaceFound.Touched
    val stamp = tab.stamp()
    val found = place(tab.text())
    if (tab.gone()) return PlaceFound.Gone
    if (tab.touched()) return PlaceFound.Touched
    if (tab.stamp() != stamp) continue
    return if (found == null) PlaceFound.NotFound else PlaceFound.Put(found)
  }
  return PlaceFound.NotFound
}

/**
 * Whether a change of a tab's text or caret is the user's: it came with a key or the pointer ([input]), not with a
 * reload of the file from the disk ([external]), and it is not j3's own putting of the place ([ours]). What the
 * platform itself does to a tab that opens (it puts the caret where it last was) comes with no key.
 */
internal fun userTouched(input: Boolean, external: Boolean, ours: Boolean): Boolean = input && !external && !ours
