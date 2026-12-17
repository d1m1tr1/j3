package j3.ui.chat

import j3.diagram.Tone
import j3.ui.Shade
import j3.ui.kit.DiagramShades

/** Both Compose and Swing choose the current theme from this shade when they paint a diagram. */
fun toneShade(tone: Tone): Shade = when (tone) {
  Tone.NODE -> DiagramShades.node
  Tone.NODE_LINE -> DiagramShades.nodeLine
  Tone.EDGE -> DiagramShades.edge
  Tone.NOTE -> DiagramShades.note
  Tone.NOTE_LINE -> DiagramShades.noteLine
  Tone.GROUP -> DiagramShades.group
  Tone.GROUND -> DiagramShades.ground
  Tone.TEXT -> DiagramShades.text
  Tone.DIM -> DiagramShades.dim
}
