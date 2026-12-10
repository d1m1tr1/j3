package j3.ui.files

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A pinch on a trackpad, and a turn of the wheel with the zoom key, in the picture tab and the PDF tab. */
class PinchZoomTest {
  @Test
  fun `a pinch gives the zoom times its scale, whole, and stays between the ends`() {
    assertEquals(150, pinchPercent(100, 1.5, 10, 800))
    assertEquals(42, pinchPercent(84, 0.5, 10, 800))
    assertEquals(800, pinchPercent(600, 2.0, 10, 800))
    assertEquals(10, pinchPercent(15, 0.1, 10, 800))
    // A scale that is no number, or not above zero, changes nothing.
    assertEquals(100, pinchPercent(100, Double.NaN, 10, 800))
    assertEquals(100, pinchPercent(100, 0.0, 10, 800))
    assertEquals(100, pinchPercent(100, -1.0, 10, 800))
    // A small pinch moves the zoom by one at least, so the fingers are never ignored.
    assertEquals(101, pinchPercent(100, 1.001, 10, 800))
    assertEquals(99, pinchPercent(100, 0.999, 10, 800))
    assertEquals(100, pinchPercent(100, 1.0, 10, 800))
  }

  @Test
  fun `the point under the fingers stays the same point of the picture`() {
    // A picture 1000 wide at 100 % begins at 12. The point 512 is its middle. At 200 % the middle is at 12 + 1000.
    assertEquals(1012, pinchPoint(512, 12, 12, 100, 200))
    // A picture that was in the middle of a wide pane and now fills it.
    assertEquals(12 + 250, pinchPoint(300 + 125, 300, 12, 50, 100))
    // A point before the picture stays before it by the same share.
    assertEquals(12 - 20, pinchPoint(2, 12, 12, 100, 200))
    assertEquals(40, pinchPoint(40, 12, 12, 100, 100))
  }

  @Test
  fun `a picture smaller than its pane stands in the middle, a larger one after the pad`() {
    assertEquals(300, pictureOrigin(1000, 400, 12))
    assertEquals(12, pictureOrigin(1000, 2000, 12))
    assertEquals(12, pictureOrigin(1000, 990, 12))
  }

  @Test
  fun `a picture that Fit shows below the smallest step is never made larger by a pinch that zooms out`() {
    // Fit can show a large picture at 5 %. The smallest step is 10 %.
    assertEquals(5, pinchPercent(5, 0.9, pictureZoomMin(5), ZOOM_MAX))
    assertEquals(6, pinchPercent(5, 1.2, pictureZoomMin(5), ZOOM_MAX))
    assertEquals(10, pictureZoomMin(40))
    assertEquals(10, pinchPercent(12, 0.5, pictureZoomMin(12), ZOOM_MAX))
  }

  @Test
  fun `a point of a page stays the same point of that page, however many pages and gaps are above it`() {
    // Page 101 of a PDF: at 100 % its box begins at 80 800 and is 800 high. At 200 % it begins at 160 590 and is 1600 high.
    assertEquals(160_590 + 800, boxPoint(80_800 + 400, 80_800, 800, 160_590, 1600))
    // A page in the middle of a wide pane, then against the pad.
    assertEquals(10 + 300, boxPoint(200 + 150, 200, 600, 10, 1200))
    // A point in the gap above a page stays above it.
    assertEquals(100 - 10, boxPoint(45, 50, 400, 100, 800))
    assertEquals(7, boxPoint(7, 0, 0, 30, 60))
  }

  @Test
  fun `a turn of the wheel zooms by a tenth for each notch, and away from the user is in`() {
    assertEquals(1.1, wheelScale(-1.0), 1e-9)
    assertEquals(1 / 1.1, wheelScale(1.0), 1e-9)
    assertEquals(1.0, wheelScale(0.0), 1e-9)
    // A touchpad gives parts of a notch.
    assertTrue(wheelScale(-0.25) > 1.0 && wheelScale(-0.25) < 1.1)
    // One event never zooms by more than four notches.
    assertEquals(wheelScale(-4.0), wheelScale(-40.0), 1e-9)
  }

  @Test
  fun `the wheel zooms with Ctrl, and on a Mac with Command too`() {
    assertTrue(wheelZooms(control = true, meta = false, mac = false))
    assertTrue(wheelZooms(control = true, meta = false, mac = true))
    assertTrue(wheelZooms(control = false, meta = true, mac = true))
    assertFalse(wheelZooms(control = false, meta = true, mac = false))
    assertFalse(wheelZooms(control = false, meta = false, mac = true))
  }
}
