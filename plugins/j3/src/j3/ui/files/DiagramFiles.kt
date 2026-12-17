package j3.ui.files

import j3.diagram.MERMAID_ENDINGS
import j3.diagram.hasDiagramEnding

/** The diagram editor and the status bar identify a file by its name alone. */
enum class DiagramFileKind(val title: String, val endings: Set<String>) {
  MERMAID("Mermaid", MERMAID_ENDINGS),
}

fun diagramFileKind(name: String): DiagramFileKind? = DiagramFileKind.entries.firstOrNull { hasDiagramEnding(name, it.endings) }
