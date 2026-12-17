package j3.diagram

/**
 * The language of a fenced block that j3 can draw. PlantUML adds its own value here. Every place that asks whether a
 * fence is a diagram asks [diagramLanguage].
 */
enum class DiagramLanguage { MERMAID }

const val FILE_LEFT_OUT = "j3 left out the styling and links of this file."
const val FILE_TOO_LARGE = "This file is too large to draw."

fun fileTooLarge(chars: Int): Boolean = chars > TEXT_MAX

internal val MERMAID_ENDINGS = setOf("mmd", "mermaid")

fun isMermaidFile(name: String): Boolean = hasDiagramEnding(name, MERMAID_ENDINGS)

/** A diagram file needs a name before the final dot. The ending can be in either case. */
internal fun hasDiagramEnding(name: String, endings: Set<String>): Boolean {
  val dot = name.lastIndexOf('.')
  if (dot <= 0) return false
  val ending = name.substring(dot + 1)
  return endings.any { ending.equals(it, ignoreCase = true) }
}

/** The language of a fence by its first word, in any case. Null for a fence that is no diagram. */
fun diagramLanguage(fence: String): DiagramLanguage? = when {
  fence.equals("mermaid", ignoreCase = true) -> DiagramLanguage.MERMAID
  else -> null
}

/** The kinds of Mermaid diagram that j3 draws. [title] is the head word of the card and the name of the tab. */
enum class DiagramKind(val title: String) {
  FLOWCHART("Flowchart"),
  SEQUENCE("Sequence diagram"),
}

/** What the first line of a Mermaid text says that the text is. */
sealed interface BlockKind {
  /** A kind j3 draws. [line] is the line of the kind word (from 1). [rest] is the trimmed text after the word on its line. */
  data class Drawn(val kind: DiagramKind, val line: Int, val rest: String) : BlockKind

  /** A kind of Mermaid that j3 does not draw. [name] is its plain name, as `a class diagram`. */
  data class Other(val name: String) : BlockKind

  /** No kind that Mermaid knows. [line] is the line of the first word, or 1 when there is none. */
  data class Unknown(val line: Int) : BlockKind

  /** Front matter that begins at [line] with `---` and has no end. */
  data class NoEnd(val line: Int) : BlockKind
}

/** The head word of a card while j3 does not know the kind, or for a kind that j3 does not draw. */
const val DIAGRAM_HEAD = "Diagram"

/** The words for a mistake in the first line. */
const val UNKNOWN_KIND = "j3 does not know this kind of diagram."

/** The words for front matter with no end. */
const val NO_FRONT_END = "the front matter that begins with --- has no end."

/** The line under the text of a block that j3 does not draw. [name] is the plain name of its kind. */
fun notDrawnLine(name: String): String = "j3 draws flowcharts and sequence diagrams. This is $name."

/** The kind words of Mermaid that j3 does not draw, to their plain names. The words are compared in any case. */
private val OTHER_KINDS: Map<String, String> = buildMap {
  fun kind(name: String, vararg words: String) = words.forEach { put(it.lowercase(), name) }
  kind("a class diagram", "classDiagram", "classDiagram-v2")
  kind("a state diagram", "stateDiagram", "stateDiagram-v2")
  kind("an ER diagram", "erDiagram")
  kind("a Gantt chart", "gantt")
  kind("a pie chart", "pie")
  kind("a user journey", "journey")
  kind("a Git graph", "gitGraph")
  kind("a mind map", "mindmap")
  kind("a timeline", "timeline")
  kind("a quadrant chart", "quadrantChart")
  kind("a requirement diagram", "requirementDiagram")
  kind("a C4 diagram", "C4Context", "C4Container", "C4Component", "C4Dynamic", "C4Deployment")
  kind("a Sankey diagram", "sankey", "sankey-beta")
  kind("an XY chart", "xychart", "xychart-beta")
  kind("a block diagram", "block", "block-beta")
  kind("a packet diagram", "packet", "packet-beta")
  kind("a kanban board", "kanban")
  kind("an architecture diagram", "architecture", "architecture-beta")
}

/**
 * The kind of a Mermaid [text], from its first line that says something. Empty lines, lines that begin with `%%`, a
 * `%%{ … }%%` directive (also over several lines, and with a comment after its end) and front matter (a first line `---` to the next line `---`) are
 * skipped. The first word of the next line, up to a space or `;`, gives the kind. The text is read forward once.
 */
fun blockKind(text: String): BlockKind = blockKind(text, MermaidMetadata())

/** One reading only. Directives can span lines, both before and after the kind. */
internal class MermaidMetadata {
  var leftOut = false
  private var directiveLine: Int? = null
  private var needName = false

  val unclosedDirective: Mistake?
    get() = directiveLine?.let { Mistake(it, "the directive that begins with %%{ has no end.") }

  fun skipDirective(line: String, number: Int): Boolean {
    val body = when {
      directiveLine != null -> line
      line.startsWith("%%{") -> {
        directiveLine = number
        needName = true
        line.substring(3).trimStart()
      }
      else -> return false
    }
    if (needName && body.isNotEmpty()) {
      val name = body.takeWhile { it != ':' && it != '}' && !it.isWhitespace() }
      if (name == "init" || name == "initialize") leftOut = true
      needName = false
    }
    if ("}%%" in body) directiveLine = null
    return true
  }
}

internal fun blockKind(text: String, metadata: MermaidMetadata): BlockKind {
  var start = 0
  var line = 0
  var seen = false
  var frontLine = 0
  while (start <= text.length) {
    val newline = text.indexOf('\n', start).let { if (it < 0) text.length else it }
    line++
    val content = text.substring(start, newline).trim()
    start = newline + 1
    when {
      frontLine > 0 -> if (content == "---") frontLine = 0
      metadata.skipDirective(content, line) -> seen = true
      content.isEmpty() -> {}
      content == "---" && !seen -> {
        metadata.leftOut = true
        seen = true
        frontLine = line
      }
      content.startsWith("%%") -> seen = true
      else -> return kindOf(content, line)
    }
    if (newline == text.length) break
  }
  return when {
    frontLine > 0 -> BlockKind.NoEnd(frontLine)
    else -> BlockKind.Unknown(1)
  }
}

private fun kindOf(content: String, line: Int): BlockKind {
  var end = 0
  while (end < content.length && content[end] != ';' && !content[end].isWhitespace()) end++
  val word = content.substring(0, end).lowercase()
  val rest = content.substring(end).trim()
  return when (word) {
    "flowchart", "graph" -> BlockKind.Drawn(DiagramKind.FLOWCHART, line, rest)
    "sequencediagram" -> BlockKind.Drawn(DiagramKind.SEQUENCE, line, rest)
    else -> OTHER_KINDS[word]?.let { BlockKind.Other(it) } ?: BlockKind.Unknown(line)
  }
}
