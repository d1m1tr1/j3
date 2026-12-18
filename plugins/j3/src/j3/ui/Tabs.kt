package j3.ui

import j3.ui.kit.FOCUS_OFFSET_BUTTON
import j3.ui.kit.FOCUS_RING
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.TAB_UNDERLINE
import j3.ui.kit.kitType

/**
 * One word of a row of tabs: its [label], the [count] that stands dim beside it (null for none), whether it can be
 * picked ([enabled]), and what it says under the pointer ([tip]).
 */
data class TabWord(
  val label: String, val count: Int? = null, val enabled: Boolean = true, val tip: String? = null,
  /** The count as words, in place of [count]: «…» while it is read. Null: [count] is said. */
  val countText: String? = null,
) {
  /** What stands dim beside the word: [countText], else [count]; null for nothing. */
  fun countShown(): String? = countText ?: count?.toString()
}

/**
 * The spacing of a compact strip. [textSize] and [countSize] describe the default appearance size for drawings.
 */
data class TabsLook(val gap: Int, val padY: Int, val line: Int, val textSize: Int, val countSize: Int, val countGap: Int)

val TABS_LOOK = kitType().let {
  TabsLook(KitSpace.s4, KitSpace.s0_5, TAB_UNDERLINE, it.body.size, it.secondary.size, KitSpace.s1)
}

/** A tab as it is drawn: the colour of its word, of the [line] under it (null for none) and of its count, as `0xRRGGBB`. */
data class TabLook(val text: Int, val line: Int?, val count: Int)

/**
 * The look of a tab that is [selected] or not, that can be picked ([enabled]) or not, in the theme that is [dark]
 * or light: the active word in the colour of the text over the accent line, any other dim, one that is off quiet.
 */
fun tabLook(selected: Boolean, enabled: Boolean, dark: Boolean): TabLook {
  val muted = KitColor.InkMuted.of(dark)
  val subtle = KitColor.InkSubtle.of(dark)
  return when {
    !enabled -> TabLook(subtle, null, subtle)
    selected -> TabLook(KitColor.Ink.of(dark), KitColor.AccentText.of(dark), muted)
    else -> TabLook(muted, null, muted)
  }
}

/** The words of the tabs on the ground they stand on, in the theme that is [dark] or light: for the states sheet and its test. */
fun tabInks(dark: Boolean): List<Ink> {
  val ground = KitColor.SurfaceIsland.of(dark)
  val on = tabLook(selected = true, enabled = true, dark = dark)
  val other = tabLook(selected = false, enabled = true, dark = dark)
  return listOf(Ink("active tab", on.text, ground), Ink("tab", other.text, ground), Ink("count of a tab", other.count, ground))
}

/** A key that moves in a row of tabs. */
enum class TabKey { PREVIOUS, NEXT, FIRST, LAST }

/** The [TabKey] of the AWT key [code]; null for a key that is not one. */
fun tabKey(code: Int): TabKey? = when (code) {
  java.awt.event.KeyEvent.VK_LEFT, java.awt.event.KeyEvent.VK_UP -> TabKey.PREVIOUS
  java.awt.event.KeyEvent.VK_RIGHT, java.awt.event.KeyEvent.VK_DOWN -> TabKey.NEXT
  java.awt.event.KeyEvent.VK_HOME -> TabKey.FIRST
  java.awt.event.KeyEvent.VK_END -> TabKey.LAST
  else -> null
}

/**
 * The tab after [key] from [current] (-1 for none) among tabs of which [enabled] says which can be picked: the next
 * one that can be, in the key's direction; the place stays when there is none. -1 for no tabs.
 */
fun tabMove(current: Int, enabled: List<Boolean>, key: TabKey): Int {
  if (enabled.isEmpty()) return -1
  val found = when (key) {
    TabKey.NEXT -> (current + 1..enabled.lastIndex).firstOrNull { enabled[it] }
    TabKey.PREVIOUS -> (current - 1 downTo 0).firstOrNull { enabled[it] }
    TabKey.FIRST -> enabled.indices.firstOrNull { enabled[it] }
    TabKey.LAST -> enabled.indices.lastOrNull { enabled[it] }
  }
  return found ?: current
}

/** What a tab is called for whoever does not see it: its word, and its count after a comma. */
fun tabName(word: TabWord): String = word.label + (word.countShown()?.let { ", $it" } ?: "")

/** The tab under the point [x] of a row whose words are [widths] wide and [gap] apart; null between two words and outside the row. */
fun tabAt(x: Int, widths: List<Int>, gap: Int): Int? {
  var left = 0
  for ((index, width) in widths.withIndex()) {
    if (x in left until left + width) return index
    left += width + gap
  }
  return null
}

/** How wide a row of tabs is whose words are [widths] wide and [gap] apart. */
fun tabsWidth(widths: List<Int>, gap: Int): Int = widths.sum() + gap * (widths.size - 1).coerceAtLeast(0)

/** The ring round the picked tab of a row the keyboard reached (board `FilesStates`, section 1): [width] px, [offset] px away from the word, corners of [corner]. */
data class TabRing(val width: Int, val offset: Int, val corner: Int)

val TAB_RING = TabRing(FOCUS_RING, FOCUS_OFFSET_BUTTON, KitRadius.control)

/** Whether the ring is drawn: the row has the keyboard ([focused]), and not because a press of the mouse gave it ([byPointer]). */
fun tabRing(focused: Boolean, byPointer: Boolean): Boolean = focused && !byPointer
