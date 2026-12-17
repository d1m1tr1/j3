package j3.ui.files

import com.intellij.testFramework.LightVirtualFile
import j3.ui.typeOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DiagramFilesTest {
  @Test
  fun `only a complete Mermaid ending after a name identifies a diagram file`() {
    for (name in listOf("a.mmd", "A.MERMAID", "architecture.api.MmD")) {
      assertEquals(DiagramFileKind.MERMAID, diagramFileKind(name), name)
    }
    for (name in listOf("a.md", "a.mmd.bak", ".mmd", ".mermaid", "mmd", "a.mmd ", "")) {
      assertNull(diagramFileKind(name), name)
    }
  }

  @Test
  fun `the ordinary text provider leaves Mermaid and other dedicated file types to their editors`() {
    for (name in listOf("a.mmd", "A.MERMAID", "a.md", "a.pdf", "a.png")) {
      assertFalse(plainTextEditorName(name), name)
    }
    assertTrue(plainTextEditorName("a.mmd.bak"))
    assertTrue(plainTextEditorName("plain.txt"))
  }

  @Test
  fun `the status bar calls both endings Mermaid and still names Markdown`() {
    assertEquals("Mermaid", typeOf(LightVirtualFile("a.mmd")))
    assertEquals("Mermaid", typeOf(LightVirtualFile("A.MERMAID")))
    assertEquals("Markdown", typeOf(LightVirtualFile("a.md")))
  }
}
