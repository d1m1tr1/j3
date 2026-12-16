package j3.diagram

/** The way the ranks of a flowchart go on the screen. */
enum class Direction { DOWN, UP, RIGHT, LEFT }

/** A flowchart as it was read: its nodes, edges and groups, each in the order of its first place in the text. */
data class Flowchart(val direction: Direction, val nodes: List<FlowNode>, val edges: List<FlowEdge>, val groups: List<FlowGroup>)

/** The shapes j3 draws. A shape that Mermaid has and j3 does not draw is read as a [BOX]. */
enum class Shape { BOX, ROUND, STADIUM, DIAMOND, CIRCLE }

/** A node: its [id], [shape] and [text] (with `\n` between its lines), and the index of its [group], if any. */
data class FlowNode(val id: String, val shape: Shape, val text: String, val group: Int?)

/** One end of an edge: a node or a group, by its index. */
sealed interface End {
  data class Node(val index: Int) : End
  data class Group(val index: Int) : End
}

/** The line of an edge. */
enum class EdgeLine { SOLID, DOTTED, THICK }

/** An edge from [from] to [to], with the [head] at [to], the [tail] at [from], and its [label], if any. */
data class FlowEdge(val from: End, val to: End, val line: EdgeLine, val head: Head, val tail: Head, val label: String?)

/** A subgraph: its [id], its [title] (empty for none), and the index of the subgraph it stands in. */
data class FlowGroup(val id: String, val title: String, val parent: Int?)

/** One statement of a text: its [line] (from 1) and its trimmed [text]. */
internal class Statement(val line: Int, val text: String)

/**
 * The statements of [text] after the line [fromLine], with the statements of [first] (the rest of line [fromLine])
 * before them. A statement ends at a line end, or at a `;` outside double quotes and outside a shape. A line that
 * begins with `%%` is no statement. An empty statement is none. The text is read forward once.
 */
internal fun statements(text: String, fromLine: Int, first: String): List<Statement> {
  val out = ArrayList<Statement>()
  splitLine(first, fromLine, out)
  var start = 0
  var line = 1
  while (line <= fromLine && start <= text.length) {
    val newline = text.indexOf('\n', start)
    if (newline < 0) return out
    start = newline + 1
    line++
  }
  while (start <= text.length) {
    val newline = text.indexOf('\n', start).let { if (it < 0) text.length else it }
    splitLine(text.substring(start, newline), line, out)
    if (newline == text.length) break
    start = newline + 1
    line++
  }
  return out
}

/**
 * Adds the statements of one [content] line to [out]. A shape begins at an opener whose last character before it,
 * past spaces, is a character of an id. It ends at its own closer, so another bracket inside it is text. Text in
 * double quotes and a label between `|` hold no end of a statement either.
 */
private fun splitLine(content: String, line: Int, out: MutableList<Statement>) {
  if (content.trimStart().startsWith("%%")) return
  var quoted = false
  var label = false
  var closers: List<String>? = null
  var last = ' '
  var start = 0
  var i = 0
  while (i < content.length) {
    val c = content[i]
    val inShape = closers
    when {
      c == '"' -> quoted = !quoted
      quoted -> {}
      inShape != null -> {
        val closer = inShape.firstOrNull { content.startsWith(it, i) }
        if (closer != null) {
          closers = null
          i += closer.length
          last = ']'
          continue
        }
      }
      c == '|' -> label = !label
      label -> {}
      (c == '[' || c == '(' || c == '{' || c == '>') && isIdChar(last) -> {
        val opener = OPENERS.first { content.startsWith(it.open, i) }
        closers = opener.close
        i += opener.open.length
        continue
      }
      c == ';' -> {
        add(content.substring(start, i), line, out)
        start = i + 1
      }
    }
    if (!c.isWhitespace()) last = c
    i++
  }
  add(content.substring(start), line, out)
}

private fun add(piece: String, line: Int, out: MutableList<Statement>) {
  val text = piece.trim()
  if (text.isNotEmpty()) out.add(Statement(line, text))
}

/** The first words of statements that are read and left out: styling, links and the direction of a subgraph. */
private val LEFT_OUT = setOf("direction", "classDef", "class", "style", "linkStyle", "click")

/** The first word of [text], up to a space or the end. */
private fun firstWord(text: String): String {
  var end = 0
  while (end < text.length && !text[end].isWhitespace()) end++
  return text.substring(0, end)
}

/**
 * Reads a Mermaid flowchart. A statement with a mistake gives one mistake and is left. The reading stops after
 * [MISTAKES_SHOWN] mistakes. With one mistake or more the result is [Read.Bad]. [stop] is asked once for each
 * statement. Nothing is read backward, and nesting is kept in lists, not in calls.
 */
fun readFlowchart(text: String, stop: Stop = Stop { false }): Read<Flowchart> = FlowReader(stop).read(text)

/** A mistake of one statement, thrown inside the statement's reading. */
private class Wrong(val words: String) : RuntimeException(null, null, false, false)

private class NodeBuild(val id: String, var shape: Shape, var text: String, var shaped: Boolean, var group: Int?)

private class FlowReader(private val stop: Stop) {
  private val nodes = ArrayList<NodeBuild>()
  private val nodeIndex = HashMap<String, Int>()
  private val mistakes = ArrayList<Mistake>()

  fun read(text: String): Read<Flowchart> {
    val kind = blockKind(text)
    if (kind !is BlockKind.Drawn || kind.kind != DiagramKind.FLOWCHART) return Read.Bad(listOf(Mistake(1, UNKNOWN_KIND)))
    var end = 0
    while (end < kind.rest.length && kind.rest[end] != ';' && !kind.rest[end].isWhitespace()) end++
    val word = kind.rest.substring(0, end)
    val direction = when (word) {
      "", "TB", "TD" -> Direction.DOWN
      "BT" -> Direction.UP
      "LR" -> Direction.RIGHT
      "RL" -> Direction.LEFT
      else -> {
        mistakes.add(Mistake(kind.line, "j3 does not know the direction \"${takeWhole(word, 40)}\"."))
        Direction.DOWN
      }
    }
    for (statement in statements(text, kind.line, kind.rest.substring(end))) {
      if (mistakes.size >= MISTAKES_SHOWN) break
      stop.check()
      try {
        statement(statement.text)
      } catch (wrong: Wrong) {
        mistakes.add(Mistake(statement.line, wrong.words))
      }
    }
    if (mistakes.isNotEmpty()) return Read.Bad(mistakes.take(MISTAKES_SHOWN))
    return Read.Ok(Flowchart(direction, nodes.map { FlowNode(it.id, it.shape, it.text, it.group) }, emptyList(), emptyList()))
  }

  private fun statement(text: String) {
    if (firstWord(text) in LEFT_OUT) return
    val cursor = Cursor(text)
    readNode(cursor) ?: throw Wrong(cannotRead(text, 0))
    cursor.spaces()
    if (!cursor.atEnd()) throw Wrong(cannotRead(text, cursor.at))
  }

  /**
   * A node at the place of [cursor]: an id, its shape if it has one, and a `:::name` that is left out. The node is
   * made, or given its shape when it was bare before. Null when no id stands there.
   */
  private fun readNode(cursor: Cursor): Int? {
    val id = cursor.id() ?: return null
    val shaped = readShape(cursor)
    if (cursor.s.startsWith(":::", cursor.at)) {
      cursor.at += 3
      while (!cursor.atEnd() && (isIdChar(cursor.s[cursor.at]) || cursor.s[cursor.at] == '-')) cursor.at++
    }
    val index = nodeIndex[id]
    if (index == null) {
      nodes.add(NodeBuild(id, shaped?.first ?: Shape.BOX, shaped?.second ?: id, shaped = shaped != null, group = null))
      nodeIndex[id] = nodes.size - 1
      return nodes.size - 1
    }
    val node = nodes[index]
    if (shaped != null && !node.shaped) {
      node.shape = shaped.first
      node.text = shaped.second
      node.shaped = true
    }
    return index
  }

  /** The shape and the text right after an id, or null when no opener stands there. */
  private fun readShape(cursor: Cursor): Pair<Shape, String>? {
    val s = cursor.s
    val opener = OPENERS.firstOrNull { s.startsWith(it.open, cursor.at) } ?: return null
    cursor.at += opener.open.length
    val textStart = cursor.at
    cursor.spaces()
    val raw: String
    if (!cursor.atEnd() && s[cursor.at] == '"') {
      val close = s.indexOf('"', cursor.at + 1)
      if (close < 0) throw Wrong("the text that begins with \" has no end.")
      raw = s.substring(cursor.at + 1, close)
      cursor.at = close + 1
      cursor.spaces()
      val closer = opener.close.firstOrNull { s.startsWith(it, cursor.at) } ?: throw Wrong(cannotRead(s, cursor.at))
      cursor.at += closer.length
    } else {
      var end = -1
      var closer = ""
      for (candidate in opener.close) {
        val at = s.indexOf(candidate, textStart)
        if (at >= 0 && (end < 0 || at < end)) {
          end = at
          closer = candidate
        }
      }
      if (end < 0) throw Wrong("the shape that begins with ${opener.open} has no end.")
      raw = s.substring(textStart, end)
      cursor.at = end + closer.length
    }
    return opener.shape to labelText(raw)
  }
}

/** An opener of a shape, its closers, and the shape j3 draws for it. */
private class Opener(val open: String, val close: List<String>, val shape: Shape)

/** The openers of shapes, in the order they are tried: a longer opener before its start. */
private val OPENERS = listOf(
  Opener("(((", listOf(")))"), Shape.CIRCLE),
  Opener("([", listOf("])"), Shape.STADIUM),
  Opener("((", listOf("))"), Shape.CIRCLE),
  Opener("[[", listOf("]]"), Shape.BOX),
  Opener("[(", listOf(")]"), Shape.BOX),
  Opener("[/", listOf("/]", "\\]"), Shape.BOX),
  Opener("[\\", listOf("\\]", "/]"), Shape.BOX),
  Opener("{{", listOf("}}"), Shape.BOX),
  Opener("[", listOf("]"), Shape.BOX),
  Opener("(", listOf(")"), Shape.ROUND),
  Opener("{", listOf("}"), Shape.DIAMOND),
  Opener(">", listOf("]"), Shape.BOX),
)

/** `j3 cannot read "<piece>".`: the first 40 characters from [at], with `…` when they were cut. */
private fun cannotRead(text: String, at: Int): String {
  val rest = text.substring(at)
  val piece = if (rest.length > 40) takeWhole(rest, 40) + "…" else rest
  return "j3 cannot read \"$piece\"."
}

/** A place in one statement that only moves forward. */
private class Cursor(val s: String) {
  var at = 0

  fun atEnd() = at >= s.length

  fun spaces() {
    while (at < s.length && s[at].isWhitespace()) at++
  }

  /**
   * An id at the place: letters, digits and `_`. A `-` or a `.` is part of the id only with a letter, a digit or `_`
   * at each side of it. Null when there is none.
   */
  fun id(): String? {
    val start = at
    while (at < s.length) {
      val c = s[at]
      when {
        isIdChar(c) -> at++
        (c == '-' || c == '.') && at > start && at + 1 < s.length && isIdChar(s[at + 1]) -> at++
        else -> break
      }
    }
    return if (at > start) s.substring(start, at) else null
  }
}

private fun isIdChar(c: Char) = c.isLetterOrDigit() || c == '_'
