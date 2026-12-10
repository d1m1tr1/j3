package j3.ui.chat

import j3.ui.J3Palette
import j3.ui.StateTone
import j3.ui.ThreadStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.image.BufferedImage

class ThreadTabIconTest {
  @Test
  fun `the dot of a tab says what the row of the thread says`() {
    val tones = ThreadStatus.entries.associateWith { threadTabMark("claude", "Claude Code", it)?.tone }
    assertEquals(StateTone.GREEN, tones[ThreadStatus.WORKING])
    assertEquals(StateTone.AMBER, tones[ThreadStatus.APPROVAL])
    assertEquals(StateTone.AMBER, tones[ThreadStatus.QUESTION])
    assertEquals(StateTone.RED, tones[ThreadStatus.FAILED])
    assertEquals(StateTone.RED, tones[ThreadStatus.LIMITED])
    for (quiet in listOf(ThreadStatus.DONE_UNREAD, ThreadStatus.IDLE, ThreadStatus.SETTLED)) assertNull(tones[quiet], "$quiet")
  }

  @Test
  fun `a thread with no agent keeps the lines icon`() {
    assertNull(threadTabMark("", "", ThreadStatus.IDLE))
    assertNull(threadTabMark("  ", "", ThreadStatus.WORKING))
  }

  @Test
  fun `the mark is the letter and the colours of the agent in both themes`() {
    val claude = threadTabMark("claude", "Claude Code", ThreadStatus.IDLE)!!
    assertEquals("C", claude.letter)
    assertEquals(0x3A2A22 to 0xE8A25C, claude.ground.dark to claude.ink.dark)
    assertEquals(0xF6E3D2 to 0x8A4A12, claude.ground.light to claude.ink.light)
    val codex = threadTabMark("codex", "Codex", ThreadStatus.IDLE)!!
    assertEquals(listOf("X", 0xDCEBF6, 0x1F5F8A), listOf(codex.letter, codex.ground.light, codex.ink.light))
    val other = threadTabMark("custom-1", " opencode", ThreadStatus.IDLE)!!
    assertEquals(listOf("O", 0x2B2D30, 0xB4B8BF, 0xE6E7EA, 0x4A4D54), listOf(other.letter, other.ground.dark, other.ink.dark, other.ground.light, other.ink.light))
    assertNotEquals(claude, threadTabMark("claude", "Claude Code", ThreadStatus.WORKING))
  }

  private fun picture(mark: TabMark, dark: Boolean, scale: Float = 1f): Pair<BufferedImage, ThreadTabIcon> {
    com.intellij.ui.scale.JBUIScale.setUserScaleFactorForTest(scale)
    val icon = ThreadTabIcon(mark, { dark })
    val image = BufferedImage(icon.iconWidth, icon.iconHeight, BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    icon.paintIcon(null, g, 0, 0)
    g.dispose()
    return image to icon
  }

  /** A pixel at the edge of a round shape is a blend: it is the colour of the shape within a few steps of each channel. */
  private fun near(want: Int, got: Int, tolerance: Int = 40) = listOf(16, 8, 0).all { Math.abs((want shr it and 0xFF) - (got shr it and 0xFF)) <= tolerance }

  private fun assertNear(want: Int, got: Int, message: String = "") = assertTrue(near(want, got), "$message: want #%06X, got #%06X".format(want, got))

  private fun rgb(image: BufferedImage, x: Int, y: Int) = image.getRGB(x, y) and 0xFFFFFF

  @Test
  fun `the icon paints the ground, and a dot of the tone with a ring, in each theme`() {
    try {
      for (dark in listOf(true, false)) for ((tone, shade) in mapOf(StateTone.GREEN to J3Palette.stateGreen, StateTone.AMBER to J3Palette.stateAmber, StateTone.RED to J3Palette.stateRed)) {
        val mark = threadTabMark("claude", "Claude", ThreadStatus.IDLE)!!.copy(tone = tone)
        val (image, icon) = picture(mark, dark)
        assertEquals(16, icon.iconWidth)
        assertEquals(16, icon.iconHeight)
        val ground = if (dark) mark.ground.dark else mark.ground.light
        assertEquals(ground, rgb(image, 2, 10), "ground, dark=$dark")
        assertEquals(if (dark) shade.dark else shade.light, rgb(image, 13, 3), "dot $tone, dark=$dark")
        assertTrue(image.getRGB(9, 3) ushr 24 <= 40, "the gap round the dot is clear, $tone dark=$dark")
      }
    }
    finally {
      com.intellij.ui.scale.JBUIScale.setUserScaleFactorForTest(1f)
    }
  }

  @Test
  fun `a mark with no tone paints no dot and no ring`() {
    try {
      val base = threadTabMark("claude", "Claude", ThreadStatus.IDLE)!!
      val (image) = picture(base, dark = true)
      assertEquals(base.ground.dark, rgb(image, 2, 8))
      assertEquals(255, image.getRGB(9, 3) ushr 24, "no gap is cut")
      assertEquals(0, image.getRGB(15, 0) ushr 24, "the corner of the rounded square is clear")
    }
    finally {
      com.intellij.ui.scale.JBUIScale.setUserScaleFactorForTest(1f)
    }
  }

  @Test
  fun `at twice the scale the icon is twice as big and keeps its parts in place`() {
    try {
      val mark = threadTabMark("claude", "Claude", ThreadStatus.WORKING)!!
      val (image, icon) = picture(mark, dark = true, scale = 2f)
      assertEquals(32, icon.iconWidth)
      assertEquals(mark.ground.dark, rgb(image, 4, 20))
      assertEquals(J3Palette.stateGreen.dark, rgb(image, 26, 6))
      assertTrue(image.getRGB(18, 6) ushr 24 <= 40, "the gap is clear at twice the scale")
    }
    finally {
      com.intellij.ui.scale.JBUIScale.setUserScaleFactorForTest(1f)
    }
  }

  /** The box of the pixels of [image] that are [wanted]: left, top, right, bottom (exclusive), or null for none. */
  private fun box(image: BufferedImage, wanted: (Int, Int) -> Boolean): IntArray? {
    var found: IntArray? = null
    for (x in 0 until image.width) for (y in 0 until image.height) if (wanted(x, y)) {
      val b = found ?: intArrayOf(x, y, x + 1, y + 1).also { found = it }
      b[0] = minOf(b[0], x); b[1] = minOf(b[1], y); b[2] = maxOf(b[2], x + 1); b[3] = maxOf(b[3], y + 1)
    }
    return found
  }

  @Test
  fun `the letter stands beside the dot and its ring, not under them, for C, X and A at 1x and 2x`() {
    try {
      for (id in listOf("claude", "codex", "antigravity")) for (scale in listOf(1f, 2f)) for (dark in listOf(true, false)) {
        val mark = threadTabMark(id, id, ThreadStatus.WORKING)!!
        val (withLetter) = picture(mark, dark, scale)
        val (without) = picture(mark.copy(letter = " "), dark, scale)
        val letter = box(withLetter) { x, y -> withLetter.getRGB(x, y) != without.getRGB(x, y) }
        assertTrue(letter != null, "$id has ink")
        // The dot is the pixels of its colour. The gap round it is the width of the ring, cut out of the mark.
        val shade = J3Palette.stateGreen
        val tint = if (dark) shade.dark else shade.light
        val dot = box(without) { x, y -> without.getRGB(x, y) ushr 24 == 255 && rgb(without, x, y) == tint }
        assertTrue(dot != null, "$id has a dot")
        val gap = Math.round(scale)
        val dotAndRing = intArrayOf(dot!![0] - gap, dot[1] - gap, dot[2] + gap, dot[3] + gap)
        val l = letter!!
        val d = dotAndRing
        val apart = l[2] <= d[0] || l[0] >= d[2] || l[3] <= d[1] || l[1] >= d[3]
        assertTrue(apart, "$id at ${scale}x dark=$dark: letter ${l.toList()} meets the dot and its ring ${d.toList()}")
      }
    }
    finally {
      com.intellij.ui.scale.JBUIScale.setUserScaleFactorForTest(1f)
    }
  }

  @Test
  fun `the shades of the marks are in the palette, the same as the marks j3 draws in the dark theme`() {
    assertEquals(0x3A2A22 to 0xE8A25C, J3Palette.claudeMarkGround.dark to J3Palette.claudeMarkInk.dark)
    assertEquals(0xF6E3D2 to 0x8A4A12, J3Palette.claudeMarkGround.light to J3Palette.claudeMarkInk.light)
    assertEquals(0xDCEBF6 to 0x1F5F8A, J3Palette.codexMarkGround.light to J3Palette.codexMarkInk.light)
    assertEquals(0xF5DDEF to 0x8A2A6E, J3Palette.antigravityMarkGround.light to J3Palette.antigravityMarkInk.light)
    assertEquals(0xE6E7EA to 0x4A4D54, J3Palette.plainMarkGround.light to J3Palette.plainMarkInk.light)
  }

  @Test
  fun `two icons of one mark are equal, so the platform sees no change`() {
    val mark = threadTabMark("claude", "Claude", ThreadStatus.WORKING)!!
    assertEquals(ThreadTabIcon(mark), ThreadTabIcon(mark))
    assertNotEquals(ThreadTabIcon(mark), ThreadTabIcon(mark.copy(tone = null)))
  }

  @Test
  fun `the tab of a thread whose background subagent runs has the green dot, and none after the end`() {
    val thread = j3.threads.J3Thread("A", "Title", "/x/alpha", "claude", null, j3.threads.ThreadState.IDLE, "s", 0, 0, outcome = j3.threads.TurnOutcome.DONE, finishedAt = 5, readAt = 9)
    assertEquals(StateTone.GREEN, tabMarkOf(thread.copy(backgroundAgents = 1))!!.tone)
    assertNull(tabMarkOf(thread)!!.tone)
  }
}
