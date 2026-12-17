package j3.ui.files

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DiagramTextEditorTest {
  @Test
  fun `a new window and an unknown stored choice both show text beside the diagram`() {
    assertEquals(DiagramLayout.BOTH, diagramLayout(null))
    assertEquals(DiagramLayout.BOTH, diagramLayout("PREVIEW"))
    assertEquals(listOf("Text", "Both", "Diagram"), DiagramLayout.entries.map { it.label })
    for (layout in DiagramLayout.entries) assertEquals(layout, diagramLayout(layout.name))
  }

  @Test
  fun `only local diagram files in a j3 window use this editor`() {
    assertTrue(diagramTabTakes("a.mmd", local = true, directory = false) { true })
    assertTrue(diagramTabTakes("a.MERMAID", local = true, directory = false) { true })
    assertFalse(diagramTabTakes("a.md", local = true, directory = false) { true })
    assertFalse(diagramTabTakes("a.mmd", local = false, directory = false) { true })
    assertFalse(diagramTabTakes("a.mmd", local = true, directory = true) { true })
    assertFalse(diagramTabTakes("a.mmd", local = true, directory = false) { false })
  }
}
