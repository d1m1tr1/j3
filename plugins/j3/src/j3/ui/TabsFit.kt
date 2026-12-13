package j3.ui

/**
 * The tabs of a row that is [room] wide, as their indexes in order. [widths] holds the width of each tab and [gap] the
 * space between two. All tabs are drawn when they fit without the button of width [more]. Else the longest prefix that
 * fits with the button stays. A [picked] tab that is not in it takes the place of the last one, and more tabs leave from
 * the end until it fits. The tab 0 stays while the tab 0, the picked tab and the button fit. Else the picked tab
 * stays alone, and the tab 0 goes under the button. With no pick the tab 0 stays. A [picked] outside the list means no tab is picked.
 */
fun tabsThatFit(widths: List<Int>, gap: Int, room: Int, more: Int, picked: Int): List<Int> {
  if (widths.isEmpty()) return emptyList()
  fun fits(indexes: List<Int>, extra: Int) = indexes.sumOf { widths[it] } + gap * (indexes.size - 1) + extra <= room
  val all = widths.indices.toList()
  if (fits(all, 0)) return all
  var count = 1
  while (count < widths.size && fits(all.take(count + 1), gap + more)) count++
  val prefix = all.take(count)
  if (picked <= 0 || picked !in widths.indices || picked in prefix) return prefix
  var kept = prefix.dropLast(1).ifEmpty { listOf(0) }
  while (kept.size > 1 && !fits(kept + picked, gap + more)) kept = kept.dropLast(1)
  return if (fits(kept + picked, gap + more)) kept + picked else listOf(picked)
}

/**
 * The coordinate in a Swing host panel of a Compose root coordinate of [pixels]. Swing counts pixels divided by the screen
 * scale [screenScale] only. The Compose density also holds the zoom of the IDE, so it gives a wrong point at any zoom but 100 %.
 * A scale of 0 or less counts as 1.
 */
fun hostCoordinate(pixels: Float, screenScale: Float): Int = Math.round(pixels / if (screenScale > 0f) screenScale else 1f)

/**
 * The height in a Swing host panel of a Compose content of [pixels], at the screen scale [screenScale] ([hostCoordinate]).
 * A part of a point counts as a whole point, so that the content is not cut. A scale of 0 or less counts as 1.
 */
fun hostHeight(pixels: Int, screenScale: Float): Int = kotlin.math.ceil(pixels / if (screenScale > 0f) screenScale else 1f).toInt()

/**
 * The point in a Swing host panel under a thing of its Compose root: the bottom left corner of [bounds], in pixels of that
 * root. [screenScale] is the screen scale of the panel ([hostCoordinate]). Without bounds it is the origin of the panel.
 */
fun pointUnder(bounds: androidx.compose.ui.geometry.Rect?, screenScale: Float): java.awt.Point =
  if (bounds == null) java.awt.Point(0, 0) else java.awt.Point(hostCoordinate(bounds.left, screenScale), hostCoordinate(bounds.bottom, screenScale))
