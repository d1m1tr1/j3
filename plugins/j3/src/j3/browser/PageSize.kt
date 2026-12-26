package j3.browser

import kotlin.math.roundToInt

const val PAGE_SIZE_MIN: Int = 240
const val PAGE_SIZE_MAX: Int = 3840

/** Named page sizes offered in the menu and in `browser_resize` (#130, S1–S3). */
enum class SizePreset(val label: String, val width: Int, val height: Int, val mobile: Boolean) {
  PHONE("Phone", 390, 844, mobile = true),
  TABLET("Tablet", 768, 1024, mobile = true),
  DESKTOP("Desktop", 1280, 800, mobile = false);

  companion object {
    fun byKey(key: String?): SizePreset? = when (key?.lowercase()) {
      "phone" -> PHONE
      "tablet" -> TABLET
      "desktop" -> DESKTOP
      else -> null
    }
  }
}

/** Who set the current page size: the user's holds until Reset, an agent's ends with its turn or Take over. */
enum class SizeOwner { USER, AGENT }

/** A fixed page size in CSS pixels, independent of the tab's real size (#130). */
data class PageSize(
  val width: Int,
  val height: Int,
  val preset: SizePreset? = null,
  val owner: SizeOwner = SizeOwner.USER,
  val turnStartedAt: Long? = null,
) {
  val touch: Boolean get() = preset?.mobile == true
  val byAgent: Boolean get() = owner == SizeOwner.AGENT
  val label: String get() = preset?.label ?: "Own"

  /** Swaps width and height, keeping preset and touch behavior. */
  fun turned(): PageSize = copy(width = height, height = width)
}

/** How a fixed-size page is placed and scaled inside a browser tab. [scale] is never above 1.0. */
data class ViewportFit(val scale: Double, val offsetX: Int, val offsetY: Int, val drawnWidth: Int, val drawnHeight: Int) {
  val percent: Int get() = (scale * 100.0).roundToInt().coerceIn(1, 100)
}

/** Integer pixel coordinates in either tab or page space. */
data class PagePoint(val x: Int, val y: Int)

fun validPageSize(width: Int, height: Int): Boolean = width in PAGE_SIZE_MIN..PAGE_SIZE_MAX && height in PAGE_SIZE_MIN..PAGE_SIZE_MAX

fun pageSizeError(width: Int, height: Int): String? =
  if (validPageSize(width, height)) null else "Width and height must be between $PAGE_SIZE_MIN and $PAGE_SIZE_MAX."

/** Fits [pageWidth] × [pageHeight] inside [tabWidth] × [tabHeight], centered and never scaled above 100%. */
fun fitViewport(tabWidth: Int, tabHeight: Int, pageWidth: Int, pageHeight: Int, pad: Int = 12): ViewportFit {
  val w = pageWidth.coerceAtLeast(1)
  val h = pageHeight.coerceAtLeast(1)
  val tw = tabWidth.coerceAtLeast(1)
  val th = tabHeight.coerceAtLeast(1)
  val margin = if (tw > pad * 2 && th > pad * 2) pad else 0
  val availW = (tw - margin * 2).coerceAtLeast(1)
  val availH = (th - margin * 2).coerceAtLeast(1)
  val scale = minOf(1.0, availW.toDouble() / w, availH.toDouble() / h).coerceAtLeast(1e-4)
  val drawnW = (w * scale).roundToInt().coerceIn(1, tw)
  val drawnH = (h * scale).roundToInt().coerceIn(1, th)
  val offsetX = ((tw - drawnW) / 2).coerceAtLeast(0)
  val offsetY = ((th - drawnH) / 2).coerceAtLeast(0)
  return ViewportFit(scale, offsetX, offsetY, drawnW, drawnH)
}

/** Converts a pointer position in the tab into page CSS pixels, or null if the pointer is in the quiet margin outside the page. */
fun tabToPage(tabX: Int, tabY: Int, fit: ViewportFit, pageWidth: Int, pageHeight: Int): PagePoint? {
  if (tabX < fit.offsetX || tabX >= fit.offsetX + fit.drawnWidth ||
      tabY < fit.offsetY || tabY >= fit.offsetY + fit.drawnHeight) return null
  return tabToPageClamped(tabX, tabY, fit, pageWidth, pageHeight)
}

/** Converts a pointer position in the tab into page CSS pixels, clamping margin positions to the page boundary (for drags/releases that started inside the page). */
fun tabToPageClamped(tabX: Int, tabY: Int, fit: ViewportFit, pageWidth: Int, pageHeight: Int): PagePoint {
  val px = ((tabX - fit.offsetX) / fit.scale).roundToInt().coerceIn(0, (pageWidth - 1).coerceAtLeast(0))
  val py = ((tabY - fit.offsetY) / fit.scale).roundToInt().coerceIn(0, (pageHeight - 1).coerceAtLeast(0))
  return PagePoint(px, py)
}

/** Converts page CSS pixels into tab component pixels (e.g. to position a context menu). */
fun pageToTab(pageX: Int, pageY: Int, fit: ViewportFit): PagePoint =
  PagePoint(fit.offsetX + (pageX * fit.scale).roundToInt(), fit.offsetY + (pageY * fit.scale).roundToInt())

/**
 * Tracks whether a browser tab has active or uncleaned CDP mobile/touch emulation (#130).
 * Normal pages with no fixed size skip CDP emulation commands completely until mobile emulation is used;
 * once dirty, the flag is cleared only after all three reset commands succeed.
 */
class EmulationTracker {
  @Volatile var dirty: Boolean = false
    private set

  fun shouldReconcile(size: PageSize?): Boolean = (size != null && size.touch) || dirty

  fun beginApply(size: PageSize?) {
    if (size != null && size.touch) dirty = true
  }

  fun finishClear() {
    dirty = false
  }
}

/** Translated mouse event produced by [ScaledPointerTracker] for Chromium's OSR input target. */
enum class ScaledMouseKind { ENTERED, EXITED, MOVED, PRESSED, DRAGGED, RELEASED, CLICKED }

data class ScaledMouseDispatch(val kind: ScaledMouseKind, val point: PagePoint)

/**
 * Per-button press and hover state machine for [ScaledPageHost] (#130).
 * - Ignores releases and clicks for buttons whose press started in the margin (never reached Chromium).
 * - Emits one [ScaledMouseKind.EXITED] when moving from page to margin (unless dragging) and [ScaledMouseKind.ENTERED] on return.
 */
class ScaledPointerTracker {
  private val pressedButtons = mutableSetOf<Int>()
  private val validClickButtons = mutableSetOf<Int>()
  var pointerInside: Boolean = false
    private set
  val hasPressed: Boolean get() = pressedButtons.isNotEmpty()

  fun reset() {
    pressedButtons.clear()
    validClickButtons.clear()
    pointerInside = false
  }

  fun onPress(ptInside: PagePoint?, button: Int): List<ScaledMouseDispatch> {
    validClickButtons.remove(button)
    if (ptInside == null) return emptyList()
    pressedButtons.add(button)
    val out = ArrayList<ScaledMouseDispatch>(2)
    if (!pointerInside) {
      pointerInside = true
      out += ScaledMouseDispatch(ScaledMouseKind.ENTERED, ptInside)
    }
    out += ScaledMouseDispatch(ScaledMouseKind.PRESSED, ptInside)
    return out
  }

  fun onDrag(ptClamped: PagePoint): List<ScaledMouseDispatch> {
    if (pressedButtons.isEmpty()) return emptyList()
    return listOf(ScaledMouseDispatch(ScaledMouseKind.DRAGGED, ptClamped))
  }

  fun onRelease(ptInside: PagePoint?, ptClamped: PagePoint, button: Int): List<ScaledMouseDispatch> {
    if (!pressedButtons.remove(button)) return emptyList()
    val out = ArrayList<ScaledMouseDispatch>(2)
    out += ScaledMouseDispatch(ScaledMouseKind.RELEASED, ptClamped)
    if (ptInside != null) {
      validClickButtons.add(button)
    }
    else if (pressedButtons.isEmpty() && pointerInside) {
      pointerInside = false
      out += ScaledMouseDispatch(ScaledMouseKind.EXITED, ptClamped)
    }
    return out
  }

  fun onClick(ptInside: PagePoint?, button: Int): List<ScaledMouseDispatch> {
    if (!validClickButtons.remove(button) || ptInside == null) return emptyList()
    return listOf(ScaledMouseDispatch(ScaledMouseKind.CLICKED, ptInside))
  }

  fun onMove(ptInside: PagePoint?, ptClamped: PagePoint): List<ScaledMouseDispatch> {
    if (ptInside == null) {
      if (pointerInside && pressedButtons.isEmpty()) {
        pointerInside = false
        return listOf(ScaledMouseDispatch(ScaledMouseKind.EXITED, ptClamped))
      }
      return emptyList()
    }
    val out = ArrayList<ScaledMouseDispatch>(2)
    if (!pointerInside) {
      pointerInside = true
      out += ScaledMouseDispatch(ScaledMouseKind.ENTERED, ptInside)
    }
    out += ScaledMouseDispatch(ScaledMouseKind.MOVED, ptInside)
    return out
  }

  fun onHostExit(ptClamped: PagePoint): List<ScaledMouseDispatch> {
    if (!pointerInside || pressedButtons.isNotEmpty()) return emptyList()
    pointerInside = false
    return listOf(ScaledMouseDispatch(ScaledMouseKind.EXITED, ptClamped))
  }
}
