package j3.dev

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Rectangle
import java.awt.image.BufferedImage

class TabLineDevTest {
  private fun image(width: Int, height: Int, ground: Int, draw: (java.awt.Graphics2D) -> Unit = {}): BufferedImage =
    BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).also {
      val g = it.createGraphics()
      g.color = Color(ground)
      g.fillRect(0, 0, width, height)
      draw(g)
      g.dispose()
    }

  @Test
  fun `a line of the colour is found, in units of the window, and a second copy too`() {
    val screen = image(800, 200, 0xFFFFFF) { g ->
      g.color = Color(0x844470)
      g.fillRect(600, 160, 226, 4)
      g.fillRect(150, 160, 226, 4)
    }
    assertEquals(listOf(Rectangle(75, 80, 113, 2), Rectangle(300, 80, 100, 2)), colourRuns(screen, 0x844470, 2.0))
  }

  @Test
  fun `a colour that is near counts, and a thin or a short piece of the colour does not`() {
    val screen = image(400, 100, 0xFFFFFF) { g ->
      g.color = Color(0x80406C)
      g.fillRect(10, 10, 113, 2)
      g.color = Color(0x844470)
      g.fillRect(10, 40, 113, 1)
      g.fillRect(10, 60, 20, 2)
      g.fillRect(200, 10, 113, 30)
    }
    assertEquals(listOf(Rectangle(10, 10, 113, 2)), colourRuns(screen, 0x844470, 1.0))
  }

  @Test
  fun `a capture of the window is the window, and a capture of another window over it is not`() {
    val painted = image(400, 300, 0xFFFFFF) { g -> g.color = Color(0x202020); g.fillRect(0, 0, 400, 40) }
    val same = image(800, 600, 0xFAFAFA) { g -> g.color = Color(0x242424); g.fillRect(0, 0, 800, 80) }
    val other = image(800, 600, 0x1E1F22)
    assertEquals(true, sameWindow(painted, same, 2.0))
    assertEquals(false, sameWindow(painted, other, 2.0))
  }
}
