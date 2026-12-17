package j3.ui.kit

import j3.ui.Shade

/** Diagram surfaces and labels follow the kit. Arrows and paper notes use the diagram board's colours. */
object DiagramShades {
  private fun KitColor.shade() = Shade(light, dark)

  val ground = KitColor.SurfaceIsland.shade()
  val text = KitColor.Ink.shade()
  val dim = KitColor.InkMuted.shade()
  val node = KitColor.SurfaceControl.shade()
  val nodeLine = KitColor.BorderStrong.shade()
  val group = KitColor.SurfaceSunken.shade()
  val edge = Shade(0x8A8E96, 0x7C8088)
  val note = Shade(0xFFF6D6, 0x3A341F)
  val noteLine = Shade(0xE2CF8A, 0x6B5E2E)
}
