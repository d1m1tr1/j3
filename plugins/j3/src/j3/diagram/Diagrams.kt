package j3.diagram

/** The card can show a drawing, a reason to keep the source, or a list of mistakes. */
sealed interface DiagramResult {
  data class Drawn(val kind: DiagramKind, val drawing: Drawing, val description: String, val leftOut: Boolean = false) : DiagramResult {
    val title: String get() = kind.title
  }
  data class NotDrawn(val words: String) : DiagramResult
  data class Mistaken(val title: String?, val lines: List<String>) : DiagramResult
  data class TooLarge(val title: String) : DiagramResult
}

fun readDiagram(text: String, measure: Measure, stop: Stop = Stop { false }): DiagramResult {
  if (text.length > TEXT_MAX) return DiagramResult.Mistaken(null, listOf(OVER_SIZE))
  val metadata = MermaidMetadata()
  val kind = when (val header = blockKind(text, metadata)) {
    is BlockKind.Unknown -> {
      val mistake = metadata.unclosedDirective ?: Mistake(header.line, UNKNOWN_KIND)
      return DiagramResult.Mistaken(null, listOf(mistake.text))
    }
    is BlockKind.NoEnd -> return DiagramResult.Mistaken(null, listOf(Mistake(header.line, NO_FRONT_END).text))
    is BlockKind.Other -> return DiagramResult.NotDrawn(notDrawnLine(header.name))
    is BlockKind.Drawn -> header.kind
  }
  return try {
    when (kind) {
      DiagramKind.SEQUENCE -> when (val read = readSequence(text, stop)) {
        is Read.Bad -> DiagramResult.Mistaken(kind.title, read.mistakes.map { it.text })
        is Read.Ok -> {
          val diagram = read.value
          val description = described(kind, diagram.participants.size, diagram.steps.count { it is Message })
          DiagramResult.Drawn(kind, layoutSequence(diagram, measure, stop), description, read.leftOut)
        }
      }
      DiagramKind.FLOWCHART -> when (val read = readFlowchart(text, stop)) {
        is Read.Bad -> DiagramResult.Mistaken(kind.title, read.mistakes.map { it.text })
        is Read.Ok -> {
          val chart = read.value
          val description = described(kind, chart.nodes.size, chart.edges.size)
          DiagramResult.Drawn(kind, layoutFlowchart(chart, measure, stop), description, read.leftOut)
        }
      }
    }
  }
  catch (_: Stopped) {
    DiagramResult.TooLarge(kind.title)
  }
}
