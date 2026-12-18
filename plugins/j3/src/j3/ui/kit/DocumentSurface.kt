package j3.ui.kit

import java.awt.Color

/** The PDF page is white in both themes. Keep matches translucent so the underlying glyphs stay readable. */
internal object DocumentSurface {
  val activeMatch = Color(255, 150, 0, 140)
  val match = Color(255, 210, 0, 90)
  val selection = Color(KitColor.Accent.light or (90 shl 24), true)
  const val previewMinWidth = 200
  const val previewMinHeight = 120
}
