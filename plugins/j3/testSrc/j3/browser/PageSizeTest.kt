package j3.browser

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #130: pure page-size presets, range checks, scaling, and mouse coordinate transforms. */
class PageSizeTest {
  @Test
  fun `presets match S1 dimensions and touch rules`() {
    assertEquals(390 to 844, SizePreset.PHONE.width to SizePreset.PHONE.height)
    assertEquals(768 to 1024, SizePreset.TABLET.width to SizePreset.TABLET.height)
    assertEquals(1280 to 800, SizePreset.DESKTOP.width to SizePreset.DESKTOP.height)
    assertTrue(PageSize(390, 844, SizePreset.PHONE).touch)
    assertTrue(PageSize(768, 1024, SizePreset.TABLET).touch)
    assertFalse(PageSize(1280, 800, SizePreset.DESKTOP).touch)
    assertFalse(PageSize(412, 915, null).touch)
  }

  @Test
  fun `validPageSize enforces 240 to 3840 inclusive`() {
    assertTrue(validPageSize(240, 240))
    assertTrue(validPageSize(3840, 3840))
    assertTrue(validPageSize(390, 844))
    assertFalse(validPageSize(239, 800))
    assertFalse(validPageSize(800, 3841))
    assertNotNull(pageSizeError(239, 800))
    assertNotNull(pageSizeError(800, 3841))
    assertNull(pageSizeError(390, 844))
  }

  @Test
  fun `Turn swaps width and height while keeping preset and owner`() {
    val phone = PageSize(390, 844, SizePreset.PHONE, SizeOwner.USER)
    val turned = phone.turned()
    assertEquals(844, turned.width)
    assertEquals(390, turned.height)
    assertEquals(SizePreset.PHONE, turned.preset)
    assertTrue(turned.touch)
  }

  @Test
  fun `fitViewport scales down to fit, never enlarges above 100 percent, and centers`() {
    // Larger page (1280x800) in smaller tab (664x424, with 12px pad -> 640x400 room): exact 50% scale!
    val half = fitViewport(tabWidth = 664, tabHeight = 424, pageWidth = 1280, pageHeight = 800, pad = 12)
    assertEquals(0.5, half.scale, 1e-6)
    assertEquals(50, half.percent)
    assertEquals(640, half.drawnWidth)
    assertEquals(400, half.drawnHeight)
    assertEquals(12, half.offsetX)
    assertEquals(12, half.offsetY)

    // Smaller page (390x844) in huge tab (1600x1200): stays at 100%, centered!
    val full = fitViewport(tabWidth = 1600, tabHeight = 1200, pageWidth = 390, pageHeight = 844, pad = 12)
    assertEquals(1.0, full.scale, 1e-6)
    assertEquals(100, full.percent)
    assertEquals(390, full.drawnWidth)
    assertEquals(844, full.drawnHeight)
    assertEquals((1600 - 390) / 2, full.offsetX)
    assertEquals((1200 - 844) / 2, full.offsetY)

    // Turned phone (844x390) in narrow tab (300x500): scales to fit width!
    val narrow = fitViewport(tabWidth = 300, tabHeight = 500, pageWidth = 844, pageHeight = 390, pad = 12)
    assertTrue(narrow.scale < 0.35 && narrow.drawnWidth <= 276 && narrow.drawnHeight < 500, "$narrow")
  }

  @Test
  fun `tabToPage divides mouse positions by scale and rejects clicks in the margin`() {
    val fit = fitViewport(tabWidth = 664, tabHeight = 424, pageWidth = 1280, pageHeight = 800, pad = 12)
    // Margin outside page -> null
    assertNull(tabToPage(5, 200, fit, 1280, 800))
    assertNull(tabToPage(660, 200, fit, 1280, 800))
    assertNull(tabToPage(200, 5, fit, 1280, 800))
    // Top-left corner of drawn page -> (0, 0)
    assertEquals(PagePoint(0, 0), tabToPage(12, 12, fit, 1280, 800))
    // Center of drawn page (12 + 320, 12 + 200) -> (640, 400)
    assertEquals(PagePoint(640, 400), tabToPage(332, 212, fit, 1280, 800))
    // Bottom-right corner of drawn page -> clamped inside (1279, 799)
    assertEquals(PagePoint(1278, 798), tabToPage(12 + 639, 12 + 399, fit, 1280, 800))
    // Round-trip pageToTab
    assertEquals(PagePoint(332, 212), pageToTab(640, 400, fit))

    // Clamped conversion keeps drags/releases that exit into the surrounding margin on the page boundary (#130 Finding 8).
    assertEquals(PagePoint(0, 400), tabToPageClamped(0, 212, fit, 1280, 800))
    assertEquals(PagePoint(1279, 799), tabToPageClamped(663, 423, fit, 1280, 800))
  }
}
