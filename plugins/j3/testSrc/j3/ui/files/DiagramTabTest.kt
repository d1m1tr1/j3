package j3.ui.files

import com.intellij.testFramework.LightVirtualFile
import j3.diagram.DiagramKind
import j3.diagram.DiagramResult
import j3.diagram.Measure
import j3.diagram.readDiagram
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Font
import javax.swing.SwingUtilities

class DiagramTabTest {
  private val source = "flowchart TD\nA --> B"

  private fun tab(code: String = source, kind: DiagramKind = DiagramKind.FLOWCHART): DiagramTabFile {
    val result = readDiagram(code, Measure { text, _ -> text.length * 7f }) as DiagramResult.Drawn
    return DiagramTabFile(kind, code, result.drawing, result.description, Font.SANS_SERIF)
  }

  @Test
  fun `the tab is a read-only snapshot named for its diagram`() {
    val file = tab()
    assertEquals("Flowchart", file.name)
    assertFalse(file.isWritable)
    // The test registry reports Mock for every file. Check the type assigned to the light file itself.
    val type = requireNotNull(file.assignedFileType)
    assertEquals("J3Diagram", type.name)
    assertTrue(type.isBinary)
    assertTrue(type.isReadOnly)
    assertEquals("Sequence diagram", tab("sequenceDiagram\nA->>B: Hi", DiagramKind.SEQUENCE).name)
    val snapshot = file.drawing
    val longer = tab("$source\nB --> C")
    assertNotEquals(snapshot, longer.drawing)
    assertSame(snapshot, file.drawing)
    assertEquals(source, file.code)
  }

  @Test
  fun `only the first valid diagram of the same kind and exact source is reused`() {
    val invalid = tab().apply { isValid = false }
    val first = tab()
    val open = listOf(LightVirtualFile("Flowchart"), invalid, first, tab())
    assertSame(first, sameDiagram(open, DiagramKind.FLOWCHART, source))
    assertNull(sameDiagram(open, DiagramKind.SEQUENCE, source))
    assertNull(sameDiagram(open, DiagramKind.FLOWCHART, "$source\n"))
    assertNull(sameDiagram(listOf(invalid), DiagramKind.FLOWCHART, source))
  }

  @Test
  fun `the editor starts in fit and the picture controls zoom the snapshot`() = SwingUtilities.invokeAndWait {
    val file = tab()
    val editor = DiagramFileEditor(file)
    try {
      assertSame(file, editor.file)
      assertFalse(editor.isModified)
      assertTrue(editor.isValid)
      val panel = editor.picturePanel
      assertSame(panel, editor.component)
      assertSame(file.drawing, (panel.pane.content as DiagramContent).drawing)
      assertTrue(panel.pane.fit)
      panel.step(up = true)
      assertFalse(panel.pane.fit)
      assertEquals(125, panel.pane.shownPercent())
      file.isValid = false
      assertFalse(editor.isValid)
    }
    finally {
      editor.dispose()
    }
  }
}
