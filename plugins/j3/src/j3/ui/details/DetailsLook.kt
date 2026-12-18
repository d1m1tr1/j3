package j3.ui.details

import androidx.compose.ui.graphics.Color
import j3.ui.Ink
import j3.ui.QUIET_CONTRAST
import j3.ui.TEXT_CONTRAST
import j3.ui.kit.PRIMARY_BUTTON
import j3.ui.kit.kitColors
import j3.ui.kit.kitRgb

/** Text and controls in Details, on the same surfaces as the panel. */
fun detailsInks(dark: Boolean): List<Ink> {
  val c = kitColors(dark)
  fun on(name: String, text: Color, ground: Color = c.surfaceIsland, limit: Double = TEXT_CONTRAST) =
    Ink(name, text.kitRgb(), ground.kitRgb(), limit)
  return listOf(
    on("words", c.ink), on("section and fact names", c.inkMuted), on("folded summary", c.inkSubtle),
    on("folder", c.ink), on("link", c.link), on("problem", c.danger), on("waiting", c.warning),
    on("Needs you", c.warning, c.surfaceSunken), on("request age", c.inkMuted, c.surfaceSunken),
    on("request", c.ink, c.surfaceSunken), on("command", c.ink), on(PRIMARY_BUTTON, c.inkOnAccent, c.accent),
    on("Deny", c.ink, c.surfaceSunken), on("Show in thread", c.link, c.surfaceSunken),
    on("active row", c.ink, c.successSurface!!), on("elapsed", c.success, c.successSurface),
    on("active command", c.inkMuted, c.surfaceControl), on("skill chip", c.inkMuted, c.surfaceControl),
    on("chosen project", c.ink, c.selection), on("chosen count", c.inkOnSelectionMuted, c.selection),
    on("icon", c.inkMuted, limit = QUIET_CONTRAST), on("disabled", c.inkSubtle, limit = QUIET_CONTRAST),
  )
}
