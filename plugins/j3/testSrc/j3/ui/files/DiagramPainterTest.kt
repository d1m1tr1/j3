package j3.ui.files

import j3.diagram.DiagramResult
import j3.diagram.DrawItem
import j3.diagram.Drawing
import j3.diagram.Tone
import j3.diagram.readDiagram
import j3.ui.chat.AwtMeasure
import j3.ui.chat.toneShade
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Font
import java.awt.image.BufferedImage
import kotlin.math.ceil

class DiagramPainterTest {
  private val chart = """
    flowchart TD
    A[Paste] --> B{Has pictures?}
    B -->|yes| C[Attach pictures]
    B -->|no| D(Has text?)
    C --> E[Insert text]
    D -->|yes| E
  """.trimIndent()

  private fun drawing(source: String): Drawing =
    (readDiagram(source, AwtMeasure(Font.SANS_SERIF)) as DiagramResult.Drawn).drawing

  private fun paint(drawing: Drawing, unit: Int): BufferedImage {
    val width = ceil(drawing.width * unit).toInt()
    val height = ceil(drawing.height * unit).toInt()
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    try {
      g.color = Color.WHITE
      g.fillRect(0, 0, width, height)
      paintDrawing(g, drawing, unit.toDouble(), Font.SANS_SERIF) {
        when (it) {
          Tone.GROUND -> Color.WHITE
          Tone.NODE -> Color.YELLOW
          Tone.TEXT -> Color.BLACK
          else -> Color.BLUE
        }
      }
    }
    finally {
      g.dispose()
    }
    return image
  }

  private fun BufferedImage.pixels() = getRGB(0, 0, width, height, null, 0, width)

  @Test
  fun `flowchart fills labels and edges follow the scale and repeat exactly`() {
    val drawing = drawing(chart)
    val node = drawing.items.filterIsInstance<DrawItem.Box>().first()
    val points = drawing.items.filterIsInstance<DrawItem.Line>().first().points
    for (unit in listOf(1, 2)) {
      val image = paint(drawing, unit)
      val x = (node.x + 3).toInt() * unit
      val y = (node.y + node.h / 2).toInt() * unit
      assertEquals(Color.YELLOW.rgb, image.getRGB(x, y))
      assertEquals(Color.WHITE.rgb, image.getRGB(1, 1))
      val edgeX = ((points[0] + points[points.size - 2]) * unit / 2).toInt()
      val edgeY = ((points[1] + points.last()) * unit / 2).toInt()
      assertNotEquals(Color.WHITE.rgb, image.getRGB(edgeX, edgeY))
      val inside = image.getSubimage(x, ((node.y + 2) * unit).toInt(), ((node.w - 6) * unit).toInt(), ((node.h - 4) * unit).toInt())
      assertTrue(inside.pixels().any { it == Color.BLACK.rgb })
      assertArrayEquals(image.pixels(), paint(drawing, unit).pixels())
    }
  }

  @Test
  fun `rounding a narrow width never pushes the last row past the bottom at full size or minimum fit`() {
    fun check(width: Float, percent: Int) {
      val lastRow = DrawItem.Box(0f, 29_000f, width, 1_000f, 0f, Tone.NODE, null)
      val content = DiagramContent(Drawing(width, 30_000f, listOf(lastRow)), Font.SANS_SERIF, 1.0)
      val w = (content.width * percent / 100).coerceAtLeast(1)
      val h = content.height * percent / 100
      // Paint only the last few rows and the space just below the pane's drawing.
      val image = BufferedImage(w, 20, BufferedImage.TYPE_INT_ARGB)
      val g = image.createGraphics()
      try {
        content.draw(g, 0, 10 - h, w, h)
      }
      finally {
        g.dispose()
      }
      assertNotEquals(0, image.getRGB(0, 8))
      assertEquals(0, image.getRGB(0, 11))
    }
    check(100.25f, 100)
    check(75.25f, 1)
  }

  @Test
  fun `diagram content rounds up and paints at the pane origin with the current kit colours`() {
    val drawing = Drawing(20.5f, 10.5f, listOf(DrawItem.Box(0f, 0f, 20f, 10f, 0f, Tone.NODE, null)))
    val content = DiagramContent(drawing, Font.SANS_SERIF, 1.5)
    assertFalse(content.checkered)
    assertEquals(31, content.width)
    assertEquals(16, content.height)
    val image = BufferedImage(64, 40, BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    try {
      val transform = g.transform
      content.draw(g, 10, 8, 41, 21)
      assertEquals(transform, g.transform)
      assertEquals(0, image.getRGB(9, 7))
      val node = toneShade(Tone.NODE)
      val rgb = if (com.intellij.ui.JBColor.isBright()) node.light else node.dark
      assertEquals(Color(rgb).rgb, image.getRGB(48, 26))
    }
    finally {
      g.dispose()
    }
  }
}
