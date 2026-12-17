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
 * begins with `%%` is no statement. Only a [flowchart] uses shapes and labels between bars.
 */
internal fun statements(
  text: String, fromLine: Int, first: String, flowchart: Boolean = true, metadata: MermaidMetadata = MermaidMetadata(),
): List<Statement> {
  val out = ArrayList<Statement>()
  fun accept(content: String, line: Int) {
    val start = content.trimStart()
    if (!metadata.skipDirective(start, line) && !start.startsWith("%%")) splitLine(content, line, out, flowchart)
  }
  accept(first, fromLine)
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
    accept(text.substring(start, newline), line)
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
private fun splitLine(content: String, line: Int, out: MutableList<Statement>, flowchart: Boolean) {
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
      flowchart && c == '|' -> label = !label
      label -> {}
      flowchart && (c == '[' || c == '(' || c == '{' || c == '>') && isIdChar(last) -> {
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

private val STYLES_AND_LINKS = setOf("classDef", "class", "style", "linkStyle", "click")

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

private class FlowLimit(val words: String, val local: Boolean = false) : RuntimeException(null, null, false, false)

private const val TOO_MANY_BOXES = "This diagram has over 400 boxes."

private fun checkedLabel(text: String): String {
  if (text.length > LABEL_MAX) throw FlowLimit(LABEL_LONG, local = true)
  return text
}

private class NodeBuild(val id: String, var shape: Shape, var text: String, var shaped: Boolean, var group: Int?)

private class FlowReader(private val stop: Stop) {
  private val metadata = MermaidMetadata()
  private val nodes = ArrayList<NodeBuild>()
  private val nodeIndex = HashMap<String, Int>()
  private val edges = ArrayList<FlowEdge>()
  private val mistakes = ArrayList<Mistake>()
  private val groups = ArrayList<FlowGroup>()

  /** The open subgraphs, the innermost last, with the line of each `subgraph`. A list, not calls. */
  private val open = ArrayList<Pair<Int, Int>>()
  private var unnamed = 0

  fun read(text: String): Read<Flowchart> {
    if (text.length > TEXT_MAX) return Read.Bad(listOf(Mistake(null, OVER_SIZE)))
    val kind = blockKind(text, metadata)
    metadata.unclosedDirective?.let { return Read.Bad(listOf(it)) }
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
    for (statement in statements(text, kind.line, kind.rest.substring(end), metadata = metadata)) {
      if (mistakes.size >= MISTAKES_SHOWN) break
      stop.check()
      try {
        statement(statement.text, statement.line)
      }
      catch (limit: FlowLimit) {
        return Read.Bad(mistakes + Mistake(statement.line.takeIf { limit.local }, limit.words))
      }
      catch (wrong: Wrong) {
        mistakes.add(Mistake(statement.line, wrong.words))
      }
    }
    if (mistakes.size < MISTAKES_SHOWN) metadata.unclosedDirective?.let { mistakes.add(it) }
    if (open.isNotEmpty() && mistakes.size < MISTAKES_SHOWN) mistakes.add(Mistake(open.first().second, "the subgraph that begins here has no end."))
    if (mistakes.isNotEmpty()) return Read.Bad(mistakes.take(MISTAKES_SHOWN))
    val chart = finish(direction)
    if (chart.nodes.size > NODES_MAX) return Read.Bad(listOf(Mistake(null, TOO_MANY_BOXES)))
    return Read.Ok(chart, metadata.leftOut)
  }

  /**
   * The model, after two steps. An id that is both a node and a subgraph is the subgraph: each edge end at that node
   * ends at the subgraph, and the node goes. Then a subgraph with no node and no subgraph inside becomes a box with
   * its id and title, in its parent. The indexes are made new after both steps.
   */
  private fun finish(direction: Direction): Flowchart {
    val groupOf = HashMap<String, Int>()
    for ((index, group) in groups.withIndex()) groupOf.putIfAbsent(group.id, index)
    val nodeGroup = IntArray(nodes.size) { groupOf[nodes[it].id] ?: -1 }
    val filled = BooleanArray(groups.size)
    for ((index, node) in nodes.withIndex()) if (nodeGroup[index] < 0) node.group?.let { filled[it] = true }
    for (group in groups) group.parent?.let { filled[it] = true }
    // The new index of each group that stays, and of each node that stays or is made from an empty group.
    val groupIndex = IntArray(groups.size) { -1 }
    var kept = 0
    for (g in groups.indices) if (filled[g]) groupIndex[g] = kept++
    val nodeIndex = IntArray(nodes.size) { -1 }
    val out = ArrayList<FlowNode>()
    for ((index, node) in nodes.withIndex()) {
      if (nodeGroup[index] >= 0) continue
      nodeIndex[index] = out.size
      out.add(FlowNode(node.id, node.shape, node.text, node.group?.let { groupIndex[it] }))
    }
    val boxOf = IntArray(groups.size) { -1 }
    for ((g, group) in groups.withIndex()) {
      if (filled[g]) continue
      boxOf[g] = out.size
      out.add(FlowNode(group.id, Shape.BOX, group.title, group.parent?.let { groupIndex[it] }))
    }
    fun end(old: End): End {
      val node = (old as End.Node).index
      val g = nodeGroup[node]
      return when {
        g < 0 -> End.Node(nodeIndex[node])
        boxOf[g] >= 0 -> End.Node(boxOf[g])
        else -> End.Group(groupIndex[g])
      }
    }
    val outEdges = edges.map { it.copy(from = end(it.from), to = end(it.to)) }
    val outGroups = groups.withIndex().filter { filled[it.index] }.map { (_, group) -> group.copy(parent = group.parent?.let { groupIndex[it] }) }
    return Flowchart(direction, out, outEdges, outGroups)
  }

  /**
   * One statement: `set (link set)*`, where a set is `node (& node)*`. Each node of a set gets an edge to each node of
   * the next set, the left nodes first.
   */
  private fun statement(text: String, line: Int) {
    val word = firstWord(text)
    if (word == "direction") return
    if (word in STYLES_AND_LINKS) {
      metadata.leftOut = true
      return
    }
    if (word == "subgraph") return openGroup(text.substring(word.length).trim(), line)
    if (text == "end") {
      if (open.isEmpty()) throw Wrong("\"end\" has no subgraph to close.")
      open.removeAt(open.size - 1)
      return
    }
    val cursor = Cursor(text)
    var left = readSet(cursor)
    if (left == null) {
      if (readLink(cursor) != null) throw Wrong("the arrow has no box before it.")
      throw Wrong(cannotRead(text, 0))
    }
    while (true) {
      cursor.spaces()
      if (cursor.atEnd()) return
      val at = cursor.at
      val link = readLink(cursor) ?: throw Wrong(cannotRead(text, at))
      cursor.spaces()
      val right = readSet(cursor) ?: throw Wrong("the arrow has no box after it.")
      for (from in left!!) for (to in right) {
        if (edges.size >= EDGES_MAX) throw FlowLimit("This diagram has over 800 arrows.")
        edges.add(FlowEdge(End.Node(from), End.Node(to), link.line, link.head, link.tail, link.label))
      }
      left = right
    }
  }

  /**
   * Opens a subgraph. With no [rest]: no title, and the id `subgraph N`. `id[title]` or `id ["title"]`: that id and
   * that title. Anything else: [rest] without its quotes is both the title and the id.
   */
  private fun openGroup(rest: String, line: Int) {
    if (open.size >= DEPTH_MAX) throw FlowLimit("a subgraph is over 16 deep.", local = true)
    var id: String? = null
    var title: String? = null
    if (rest.isEmpty()) {
      unnamed++
      id = "subgraph $unnamed"
      title = ""
    } else {
      val cursor = Cursor(rest)
      val word = cursor.id()
      cursor.spaces()
      if (word != null && !cursor.atEnd() && rest[cursor.at] == '[' && rest.endsWith("]")) {
        id = word
        title = labelText(rest.substring(cursor.at + 1, rest.length - 1))
      }
    }
    if (id == null || title == null) {
      title = labelText(rest)
      id = title
    }
    groups.add(FlowGroup(id, checkedLabel(title), open.lastOrNull()?.first))
    open.add(groups.size - 1 to line)
  }

  /** The nodes of `node (& node)*` at the place of [cursor], or null when no node stands there. */
  private fun readSet(cursor: Cursor): List<Int>? {
    val first = readNode(cursor) ?: return null
    val set = arrayListOf(first)
    while (true) {
      cursor.spaces()
      if (cursor.atEnd() || cursor.s[cursor.at] != '&') return set
      cursor.at++
      cursor.spaces()
      set.add(readNode(cursor) ?: throw Wrong("\"&\" has no box after it."))
    }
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
      val name = cursor.at
      while (!cursor.atEnd()) {
        val c = cursor.s[cursor.at]
        if (c == '-') {
          // A single dash can belong to the class, but -- and -. start links even without a space.
          if (cursor.s.startsWith("--", cursor.at) || cursor.s.startsWith("-.", cursor.at)) break
        }
        else if (!isIdChar(c)) break
        cursor.at++
      }
      if (cursor.at > name) metadata.leftOut = true
    }
    val inside = open.lastOrNull()?.first
    val index = nodeIndex[id]
    if (index == null) {
      if (nodes.size >= NODES_MAX) throw FlowLimit(TOO_MANY_BOXES)
      nodes.add(NodeBuild(id, shaped?.first ?: Shape.BOX, shaped?.second ?: checkedLabel(id), shaped = shaped != null, group = inside))
      nodeIndex[id] = nodes.size - 1
      return nodes.size - 1
    }
    val node = nodes[index]
    if (node.group == null) node.group = inside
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
    return opener.shape to checkedLabel(labelText(raw))
  }
}

/** A link between two sets of nodes. */
private class Link(val line: EdgeLine, val head: Head, val tail: Head, val label: String?)

/**
 * A link at the place of [cursor], with its label, or null when no link begins there. The cursor moves only when a
 * link is read. Solid: two `-` or more, then a head, or nothing after three or more. Thick: the same with `=`. Dotted:
 * `-`, one `.` or more, `-`, then a head or nothing. A `<` before the link is a head at its start. Text in the link
 * begins with `--`, `==` or `-.` and a space. A label between `|` can follow the link.
 */
private fun readLink(cursor: Cursor): Link? {
  val s = cursor.s
  var at = cursor.at
  var tail = Head.NONE
  if (at + 1 < s.length && s[at] == '<' && (s[at + 1] == '-' || s[at + 1] == '=')) {
    tail = Head.ARROW
    at++
  }
  if (at >= s.length) return null
  val mark = s[at]
  if (mark != '-' && mark != '=') return null
  var line: EdgeLine
  var head: Head
  var text: String? = null
  var run = 0
  while (at + run < s.length && s[at + run] == mark) run++
  if (mark == '-' && run == 1) {
    var dots = 0
    while (at + 1 + dots < s.length && s[at + 1 + dots] == '.') dots++
    if (dots == 0) return null
    val after = at + 1 + dots
    line = EdgeLine.DOTTED
    if (after < s.length && s[after] == '-') {
      at = after + 1
      head = headAt(s, at)
      if (head != Head.NONE) at++
    } else if (dots == 1 && after < s.length && s[after].isWhitespace()) {
      val close = dottedClose(s, after) ?: throw Wrong("the arrow text that begins with -. has no arrow after it.")
      text = s.substring(after, close)
      at = close
      while (s[at] == '.') at++
      at++
      head = headAt(s, at)
      if (head != Head.NONE) at++
    } else {
      return null
    }
  } else {
    if (run < 2) return null
    line = if (mark == '-') EdgeLine.SOLID else EdgeLine.THICK
    at += run
    head = headAt(s, at)
    when {
      head != Head.NONE -> at++
      run >= 3 -> {}
      run == 2 && at < s.length && s[at].isWhitespace() -> {
        val opener = "$mark$mark"
        val close = s.indexOf(opener, at)
        if (close < 0) throw Wrong("the arrow text that begins with $opener has no arrow after it.")
        text = s.substring(at, close)
        at = close
        var closeRun = 0
        while (at + closeRun < s.length && s[at + closeRun] == mark) closeRun++
        at += closeRun
        head = headAt(s, at)
        if (head != Head.NONE) at++
        else if (closeRun < 3) throw Wrong("the arrow text that begins with $opener has no arrow after it.")
      }
      else -> return null
    }
  }
  cursor.at = at
  var label = text?.let { labelText(it) }
  cursor.spaces()
  if (!cursor.atEnd() && s[cursor.at] == '|') label = readBars(cursor)
  return Link(line, head, tail, label?.let(::checkedLabel))
}

/** The head at [at]: `>` an arrow, `o` a circle, `x` a cross, else none. */
private fun headAt(s: String, at: Int): Head = if (at >= s.length) Head.NONE else when (s[at]) {
  '>' -> Head.ARROW
  'o' -> Head.CIRCLE
  'x' -> Head.CROSS
  else -> Head.NONE
}

/** The start of the closing part of a dotted link's text, from [from]: one `.` or more, then `-`. Null when there is none. */
private fun dottedClose(s: String, from: Int): Int? {
  var i = from
  while (i < s.length) {
    if (s[i] != '.') {
      i++
      continue
    }
    var j = i
    while (j < s.length && s[j] == '.') j++
    if (j < s.length && s[j] == '-') return i
    i = j
  }
  return null
}

/**
 * The label between `|` at the place of [cursor]. A quoted label can hold a `|`: it is quoted when its first
 * character is `"` and the next `"` has a `|` after it. The cursor only moves forward.
 */
private fun readBars(cursor: Cursor): String {
  val s = cursor.s
  val start = cursor.at + 1
  var first = start
  while (first < s.length && s[first].isWhitespace()) first++
  if (first < s.length && s[first] == '"') {
    val close = s.indexOf('"', first + 1)
    if (close >= 0) {
      var after = close + 1
      while (after < s.length && s[after].isWhitespace()) after++
      if (after < s.length && s[after] == '|') {
        cursor.at = after + 1
        return labelText(s.substring(first + 1, close))
      }
    }
  }
  val end = s.indexOf('|', start)
  if (end < 0) throw Wrong("the label that begins with | has no end.")
  cursor.at = end + 1
  return labelText(s.substring(start, end))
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
