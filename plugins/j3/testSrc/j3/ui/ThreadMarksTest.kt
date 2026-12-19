package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ThreadMarksTest {
  private fun channel(c: Long): Double = (c / 255.0).let { if (it <= 0.04045) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
  private fun light(argb: Long): Double = 0.2126 * channel(argb shr 16 and 0xFF) + 0.7152 * channel(argb shr 8 and 0xFF) + 0.0722 * channel(argb and 0xFF)
  private fun contrast(a: Long, b: Long): Double = (maxOf(light(a), light(b)) + 0.05) / (minOf(light(a), light(b)) + 0.05)
  private fun hue(argb: Long): Double {
    val r = (argb shr 16 and 0xFF) / 255.0
    val g = (argb shr 8 and 0xFF) / 255.0
    val b = (argb and 0xFF) / 255.0
    val max = maxOf(r, g, b)
    val span = max - minOf(r, g, b)
    val at = if (max == r) ((g - b) / span) % 6 else if (max == g) (b - r) / span + 2 else (r - g) / span + 4
    return (at * 60 + 360) % 360
  }

  @Test
  fun labelColour() {
    assertEquals(listOf("Red", "Orange", "Yellow", "Green", "Teal", "Blue", "Purple", "Pink"), LABELS)
    assertEquals("Default (no label)", LABEL_DEFAULT)
    assertNull(labelArgb(null, dark = true))
    assertNull(labelArgb("", dark = true))
    assertNull(labelArgb("Mauve", dark = false))
    assertNull(labelArgb("x".repeat(1_000_000), dark = false))
    assertEquals(labelArgb("Red", dark = true), labelArgb("red", dark = true))
    for (name in LABELS) for (dark in listOf(true, false)) assertEquals(0xFFL, labelArgb(name, dark)!! shr 24, "$name is drawn whole")
    assertEquals("Red", labelNamed(" RED "))
    assertNull(labelNamed("Default (no label)"))
    assertNull(labelNamed(null))
  }

  @Test
  fun `in the dark theme the label colours are the board's own, Red and Purple made lighter to read on the selection`() {
    val board = listOf(0xFFDE6B6B, 0xFFE08855, 0xFFD6AE58, 0xFF5FAD65, 0xFF4FB3A9, 0xFF6B9BFA, 0xFFAA7AE8, 0xFFD571B5)
    assertEquals(board, LABELS.map { labelArgb(it, dark = true) })
  }

  @Test
  fun `every label colour is told from the others by hue, in the light theme by lightness as well, and from the ground it is drawn on`() {
    val hues = mapOf("Red" to 0.0, "Orange" to 22.0, "Yellow" to 41.0, "Green" to 125.0, "Teal" to 174.0, "Blue" to 220.0, "Purple" to 267.0, "Pink" to 319.0)
    for (dark in listOf(true, false)) {
      val colours = LABELS.map { it to labelArgb(it, dark)!! }
      for ((i, a) in colours.withIndex()) for (b in colours.drop(i + 1)) {
        // The dark theme's colours are the board's, and three of those (orange, green, blue) are alike in lightness. In
        // the light theme Yellow stands between Teal and Orange (about 1.09 from each), as 3 to 1 on the selection needs.
        if (!dark) assertTrue(contrast(a.second, b.second) >= 1.09, "${a.first} and ${b.first} (dark $dark): ${contrast(a.second, b.second)}")
        val apart = Math.abs(hue(a.second) - hue(b.second)).let { minOf(it, 360 - it) }
        assertTrue(apart >= 15, "${a.first} and ${b.first} (dark $dark): hues $apart apart")
      }
      for ((name, colour) in colours) {
        // The island, the frame or hover ground, and the selection of the theme.
        val grounds = if (dark) listOf(0xFF1E1F22, 0xFF2B2D30, 0xFF32426B) else listOf(0xFFFFFFFF, 0xFFF7F8FA, 0xFFEBECF0, 0xFFD4E2FF)
        for (ground in grounds) assertTrue(contrast(colour, ground) >= 3.0, "$name on its ground (dark $dark): ${contrast(colour, ground)}")
        val off = Math.abs(hue(colour) - hues.getValue(name)).let { minOf(it, 360 - it) }
        assertTrue(off <= 12, "$name is still $name (dark $dark): $off")
      }
    }
  }

  @Test
  fun `dark Red, Purple and Pink, moved up to 3 to 1 on the selection, keep the board's order of lightness`() {
    val red = labelArgb("Red", true)!!
    val purple = labelArgb("Purple", true)!!
    val pink = labelArgb("Pink", true)!!
    assertTrue(light(red) < light(purple) && light(purple) < light(pink))
    assertTrue(contrast(red, purple) >= 1.03 && contrast(purple, pink) >= 1.03, "${contrast(red, purple)} ${contrast(purple, pink)}")
  }

  private fun facts(id: String, project: String = "/w/j3", label: String? = null, unread: Boolean = false) = ThreadMarks(id, project, label, unread)
  private val threads = listOf(facts("a"), facts("b", label = "Red"), facts("c", label = "Blue", unread = true), facts("d", "/w/other", "Red", true), facts("e", "/w/other", unread = true), facts("f", label = "Mauve"))
  private fun ids(filter: MarksFilter) = filterByMarks(threads, filter) { it }.map { it.id }

  @Test
  fun `the list's filter by project, label and unread, each alone and together`() {
    assertEquals(listOf("a", "b", "c", "d", "e", "f"), ids(MarksFilter()))
    assertEquals(listOf("b", "d"), ids(MarksFilter(labels = setOf("Red"))))
    assertEquals(listOf("b", "c", "d"), ids(MarksFilter(labels = setOf("Red", "Blue"))), "several labels may be on: any of them")
    assertEquals(listOf("c", "d", "e"), ids(MarksFilter(unreadOnly = true)))
    assertEquals(listOf("a", "b", "c", "f"), ids(MarksFilter(projects = setOf("/w/j3"))))
    assertEquals(listOf("b"), ids(MarksFilter(projects = setOf("/w/j3"), labels = setOf("Red"))))
    assertEquals(listOf("c"), ids(MarksFilter(projects = setOf("/w/j3"), unreadOnly = true)))
    assertEquals(listOf("d"), ids(MarksFilter(labels = setOf("Red"), unreadOnly = true)))
    assertEquals(listOf("d"), ids(MarksFilter(projects = setOf("/w/other"), labels = setOf("Red", "Blue"), unreadOnly = true)))
    assertEquals(emptyList<String>(), ids(MarksFilter(projects = setOf("/w/j3"), labels = setOf("Red"), unreadOnly = true)))
    assertEquals(emptyList<String>(), ids(MarksFilter(projects = setOf("/w/none"))))
    assertEquals(emptyList<String>(), ids(MarksFilter(labels = setOf("Mauve"))), "a label that is none is on no thread")
    assertEquals(listOf("b", "d"), ids(MarksFilter(labels = setOf("red", "Mauve"))))
    assertFalse(MarksFilter().narrows)
    assertTrue(MarksFilter(unreadOnly = true).narrows && MarksFilter(labels = setOf("Red")).narrows && MarksFilter(projects = setOf("/w")).narrows)
    assertEquals(MarksFilter(labels = setOf("Red")), MarksFilter().withLabel("Red", on = true))
    assertEquals(MarksFilter(), MarksFilter(labels = setOf("Red")).withLabel("red", on = false))
    assertEquals(MarksFilter(), MarksFilter().withLabel("Mauve", on = true))
    assertEquals(MarksFilter(), MarksFilter(labels = setOf("red", " RED ")).withLabel("Red", on = false), "Codex on 484babc: every spelling of it goes")
    assertEquals(MarksFilter(labels = setOf("Red")), MarksFilter(labels = setOf("red")).withLabel("Red", on = true))
    val began = System.nanoTime()
    val many = List(300_000) { facts("t$it", "/w/p${it % 50}", LABELS[it % 8], it % 3 == 0) }
    assertEquals(1_000, filterByMarks(many, MarksFilter(setOf("/w/p0", "/w/p8"), setOf("Red"), unreadOnly = true)) { it }.size)
    assertTrue((System.nanoTime() - began) / 1_000_000 < 3_000)
  }

  @Test
  fun `the colour a label is drawn in is the label's own, whole, and none for no label`() {
    for (name in LABELS) for (dark in listOf(true, false)) {
      val drawn = labelColour(name, dark)!!
      assertEquals(androidx.compose.ui.graphics.Color(labelArgb(name, dark)!!), drawn, "$name dark=$dark")
    }
    assertNull(labelColour(null, dark = true))
    assertNull(labelColour("Mauve", dark = false))
    assertEquals("Purple", labelSaid(" purple"))
    assertEquals("Default", labelSaid(null))
    assertEquals("Default", labelSaid("Mauve"))
  }

  @Test
  fun `the name and circle in each grid cell select the same label`() {
    for ((i, name) in LABELS.withIndex()) {
      val left = i % 2 * 110
      val top = i / 2 * 30
      assertEquals(name, swatchAt(left + 12, top + 10, 220, 30))
      assertEquals(name, swatchAt(left + 60, top + 10, 220, 30))
    }
    assertNull(swatchAt(-1, 0, 220, 30))
    assertNull(swatchAt(220, 0, 220, 30))
    assertNull(swatchAt(0, -1, 220, 30))
    assertNull(swatchAt(0, 120, 220, 30))
    assertNull(swatchAt(0, 0, 0, 30))
  }

  @Test
  fun `the label colours are the kit's`() {
    assertEquals(j3.ui.kit.KitLabels.names, LABELS)
    for (name in LABELS) for (dark in listOf(true, false)) assertEquals(0xFF000000L or j3.ui.kit.KitLabels.of(name, dark)!!.toLong(), labelArgb(name, dark))
  }
}
