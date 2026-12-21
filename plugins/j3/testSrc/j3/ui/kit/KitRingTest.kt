package j3.ui.kit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** The still ring of the kit (#79 Task 9, from #74 Task 5): angle 0, gap 70 at the top, stroke 1.5. */
@OptIn(ExperimentalTestApi::class)
class KitRingTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun timers() = awaitSwingTimers()

  /** The pixels of [old] and [new] drawn side by side at [size], in [mode]. */
  private fun compare(size: Int, mode: KitMode, old: @androidx.compose.runtime.Composable () -> Unit, new: @androidx.compose.runtime.Composable () -> Unit): Pair<List<Int>, List<Int>> =
    pixels(mode, old) to pixels(mode, new)

  /** The pixels of [drawing], drawn alone at the same place. */
  private fun pixels(mode: KitMode, drawing: @androidx.compose.runtime.Composable () -> Unit): List<Int> {
    var out: List<Int>? = null
    runComposeUiTest {
      setContent {
        CompositionLocalProvider(LocalKit provides kitValues(mode)) {
          androidx.compose.foundation.layout.Box(Modifier.testTag("ring")) { drawing() }
        }
      }
      val map = onNodeWithTag("ring").captureToImage().toPixelMap()
      out = (0 until map.height).flatMap { y -> (0 until map.width).map { x -> map[x, y].hashCode() } }
    }
    return out!!
  }

  /** Today's NowStep ring, as NowStep.kt drew it before the kit ring (bed85bc5d59b). */
  @androidx.compose.runtime.Composable
  private fun todaysRing(size: Int, color: Color, live: Boolean) {
    Canvas(Modifier.size(size.dp)) {
      val stroke = 1.5f.dp.toPx()
      val inset = stroke / 2
      val ringSize = Size(this.size.width - stroke, this.size.height - stroke)
      val gap = if (live) 70f else 0f
      drawArc(color, -90f + gap / 2, 360f - gap, false, Offset(inset, inset), ringSize, style = Stroke(stroke))
    }
  }

  @Test
  fun `the still Live ring at 16 is pixel-equal to today's NowStep ring, in j3 Light and j3 Dark`() {
    for (mode in listOf(KitMode.Light, KitMode.Dark)) {
      val color = kitValues(mode).colors.success
      val (old, new) = compare(16, mode, { todaysRing(16, color, live = true) }, { KitRing(RingKind.Live, color, 16) })
      assertEquals(old, new, "$mode")
      val (oldClosed, newClosed) = compare(16, mode, { todaysRing(16, color, live = false) }, { KitRing(RingKind.Closed, color, 16) })
      assertEquals(oldClosed, newClosed, "$mode closed")
    }
  }

  @Test
  fun `the 12 ring and the closed, failed and dashed rings match the board's geometry`() {
    // generate.py ring(12): r = (12 - 1.5) / 2, the gap of 70 centred on the top; the dashed circle of dashedCircleGlyph.
    assertEquals(70f, RING_GAP)
    assertEquals(1.5f, RING_STROKE)
    for (kind in RingKind.entries) assertEquals(kind == RingKind.Closed || kind == RingKind.Failed, ringClosed(kind), "$kind")
    val color = Color.Red
    val (old, new) = compare(12, KitMode.Light, { todaysRing(12, color, live = true) }, { KitRing(RingKind.Live, color, 12) })
    assertEquals(old, new)
    val (failedOld, failedNew) = compare(16, KitMode.Light, { todaysRing(16, color, live = false) }, { KitRing(RingKind.Failed, color, 16) })
    assertEquals(failedOld, failedNew)
    // The dashed circle of a running subagent as Controls.kt drew it before (bed85bc5d59b): radius 9, stroke 1.7, dash 3 / 3.5 on 24.
    val (dashedOld, dashedNew) = compare(16, KitMode.Light, {
      Canvas(Modifier.size(16.dp)) {
        val unit = size.width / 24f
        drawCircle(color, radius = 9 * unit, center = Offset(12 * unit, 12 * unit),
                   style = Stroke(1.7f * unit, cap = androidx.compose.ui.graphics.StrokeCap.Round, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(3f * unit, 3.5f * unit))))
      }
    }, { KitRing(RingKind.Dashed, color, 16) })
    assertEquals(dashedOld, dashedNew)
  }

  @Test
  fun `the Ask ring is the live ring with a centre dot of 4 at 16, scaled with the ring`() {
    // generate.py ring(ask=True): a filled circle of radius size * 2 / 16.
    assertEquals(4, ASK_DOT)
    val color = kitValues(KitMode.Dark).colors.warning
    for (size in listOf(16, 12)) {
      val (old, new) = compare(size, KitMode.Dark, {
        Canvas(Modifier.size(size.dp)) {
          val stroke = 1.5f.dp.toPx()
          drawArc(color, -55f, 290f, false, Offset(stroke / 2, stroke / 2), Size(this.size.width - stroke, this.size.height - stroke), style = Stroke(stroke))
          drawCircle(color, this.size.width * 2 / 16)
        }
      }, { KitRing(RingKind.Ask, color, size) })
      assertEquals(old, new, "$size")
    }
  }
}
