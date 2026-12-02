package j3.code

/**
 * One row of a file's structure: the declaration's [name] and [kind], how deep it stands ([depth] 0 for a name of the
 * file, 1 for a member under its type), its [line] and the offset of its name ([start]). [label] is the kind as it is
 * shown (`func`, `type`, `field`), [text] the name as it is shown: a function with its parameters and result as the
 * file writes them, a Go method with its receiver.
 */
data class OutlineRow(val name: String, val kind: SymbolKind, val depth: Int, val line: Int, val label: String = "", val text: String = "", val start: Int = 0)

/** A kind as the lists show it. */
fun kindWord(kind: SymbolKind): String = when (kind) {
  SymbolKind.FUNCTION, SymbolKind.METHOD -> "func"
  SymbolKind.TYPE -> "type"
  SymbolKind.INTERFACE -> "interface"
  SymbolKind.CONSTANT -> "const"
  SymbolKind.VARIABLE -> "var"
  SymbolKind.FIELD -> "field"
  SymbolKind.PARAMETER -> "param"
  SymbolKind.IMPORT -> "import"
}

/** The names the parsers make up for what has none: an anonymous class, an object written in braces. No list shows them or their members. */
internal fun madeUp(name: String): Boolean = name == "class@anonymous" || name == "{}" || name == "this" || name == "\$this"

private fun isName(c: Char): Boolean = c == '_' || c == '$' || Character.isLetterOrDigit(c)

/** Where [name] stands in [head] as a whole word, or -1. */
private fun wordIn(head: String, name: String): Int {
  var at = head.indexOf(name)
  while (at >= 0) {
    val before = at == 0 || !isName(head[at - 1]) || name[0] == '$'
    val after = at + name.length >= head.length || !isName(head[at + name.length])
    if (before && after) return at
    at = head.indexOf(name, at + 1)
  }
  return -1
}

/** The place of the bracket that closes the one at [open], or -1 when the line ends before it. */
private fun closeOf(head: String, open: Int): Int {
  val opener = head[open]
  val closer = when (opener) {
    '(' -> ')'
    '[' -> ']'
    '<' -> '>'
    '{' -> '}'
    else -> return -1
  }
  var depth = 0
  for (k in open until head.length) {
    val c = head[k]
    // An arrow is no bracket.
    if (c == opener) depth++
    else if (c == closer && !(c == '>' && k > 0 && (head[k - 1] == '=' || head[k - 1] == '-'))) {
      if (--depth == 0) return k
    }
  }
  return -1
}

/**
 * Where a function's own words stand in its declaring line: from its name (a Go method: from its receiver) to before
 * its body. The second is where the line is cut when the whole of it is shown. Null when the name is not on the line
 * or no parameters follow it.
 */
private fun signatureRange(decl: Decl, lang: Lang?): IntRange? {
  val head = decl.head
  val at = wordIn(head, decl.name)
  if (at < 0) return null
  val from = if (lang == Lang.GO && decl.kind == SymbolKind.METHOD && head.startsWith("func (")) 5 else at
  var k = at + decl.name.length
  if (k < head.length && (head[k] == '<' || (lang == Lang.GO && head[k] == '['))) {
    val close = closeOf(head, k)
    if (close < 0) return null
    k = close + 1
  }
  if (k >= head.length || head[k] != '(') return null
  val close = closeOf(head, k)
  if (close < 0) return from until head.length
  // A result written in braces (`): { x: number } {`) is no body.
  var search = close + 1
  var colon = search
  while (colon < head.length && head[colon] == ' ') colon++
  if (colon < head.length && head[colon] == ':') {
    var brace = colon + 1
    while (brace < head.length && head[brace] == ' ') brace++
    if (brace < head.length && head[brace] == '{') {
      val end = closeOf(head, brace)
      if (end < 0) return from until head.length
      search = end + 1
    }
  }
  var stop = head.length
  for (marker in BODY_MARKS) {
    val found = head.indexOf(marker, search)
    if (found in 0 until stop) stop = found
  }
  return from until stop
}

private val BODY_MARKS = listOf("{", "=>", ";")

/** A declaration's line as the lists and the hover show it: a function's without its body, any other without the brace that opens it. At most 200 characters. */
internal fun headShown(decl: Decl, lang: Lang?): String {
  val head = decl.head.take(HEAD_MAX)
  val function = decl.kind == SymbolKind.FUNCTION || decl.kind == SymbolKind.METHOD
  val range = if (function) signatureRange(decl.copy(head = head), lang) else null
  val cut = if (range != null) head.substring(0, range.last + 1) else head.trimEnd().removeSuffix("{")
  return cut.trimEnd()
}

private fun textOf(decl: Decl, lang: Lang): String {
  if (decl.kind != SymbolKind.FUNCTION && decl.kind != SymbolKind.METHOD) return decl.name
  val range = signatureRange(decl, lang) ?: return decl.name
  return decl.head.substring(range.first, range.last + 1).trimEnd()
}

/**
 * The file's structure: its types, functions, constants and variables in the order they stand in, each type followed
 * by its members (a method written elsewhere in the file too). A member whose type the file does not declare stands
 * at the file's level. No parameters, no locals, no imports, and nothing of an anonymous class or object. The file's
 * [FileSymbols.headings] (Go's package clause) stand at their place, at the file's level.
 */
fun outline(symbols: FileSymbols): List<OutlineRow> {
  // A stylesheet's structure is its rule sets, at-rules and variables as written, each at the depth its parser gave it.
  if (symbols.lang == Lang.CSS || symbols.lang == Lang.HTML) {
    return symbols.headings.sortedBy { it.start }.map {
      OutlineRow(it.name, it.kind, it.labels?.toIntOrNull()?.coerceIn(0, 32) ?: 0, it.line, it.type ?: kindWord(it.kind), it.name, it.start)
    }
  }
  val tops = ArrayList<Decl>()
  val members = ArrayList<Decl>()
  for (decl in symbols.decls) {
    if (decl.scope != null || decl.kind == SymbolKind.IMPORT || decl.kind == SymbolKind.PARAMETER || madeUp(decl.name)) continue
    if (!memberOfType(decl)) tops += decl
    else if (!madeUp(decl.owner!!)) members += decl
  }
  tops.sortBy { it.start }
  members.sortBy { it.start }
  // The declarations a member may belong to, by name; of several the last one before it, else the first.
  val byName = HashMap<String, ArrayList<Int>>()
  for ((index, top) in tops.withIndex()) byName.getOrPut(top.name) { ArrayList() } += index
  val children = HashMap<Int, ArrayList<Decl>>()
  val alone = ArrayList<Decl>()
  for (member in members) {
    val owners = byName[member.owner]
    if (owners == null) {
      alone += member
      continue
    }
    var low = 0
    var high = owners.size - 1
    var found = owners[0]
    while (low <= high) {
      val middle = (low + high) ushr 1
      if (tops[owners[middle]].start <= member.start) {
        found = owners[middle]
        low = middle + 1
      }
      else high = middle - 1
    }
    children.getOrPut(found) { ArrayList() } += member
  }
  fun row(decl: Decl, depth: Int) = OutlineRow(decl.name, decl.kind, depth, decl.line, kindWord(decl.kind), textOf(decl, symbols.lang), decl.start)
  val out = ArrayList<OutlineRow>(tops.size + members.size + symbols.headings.size)
  val headings = symbols.headings.sortedBy { it.start }
  var heading = 0
  fun headingsBefore(start: Int) {
    while (heading < headings.size && headings[heading].start < start) {
      val decl = headings[heading++]
      out += OutlineRow(decl.name, decl.kind, 0, decl.line, decl.type ?: kindWord(decl.kind), decl.name, decl.start)
    }
  }
  var next = 0
  for ((index, top) in tops.withIndex()) {
    while (next < alone.size && alone[next].start < top.start) {
      headingsBefore(alone[next].start)
      out += row(alone[next++], 0)
    }
    headingsBefore(top.start)
    out += row(top, 0)
    children[index]?.forEach { out += row(it, 1) }
  }
  while (next < alone.size) {
    headingsBefore(alone[next].start)
    out += row(alone[next++], 0)
  }
  headingsBefore(Int.MAX_VALUE)
  return out
}

/**
 * The rows left when [typed] is looked for in what they show, in any case: a member that fits keeps its type above
 * it, and a type that fits keeps its members. Nothing typed leaves all.
 */
fun outlineFilter(rows: List<OutlineRow>, typed: String): List<OutlineRow> {
  val wanted = typed.trim()
  if (wanted.isEmpty()) return rows
  fun fits(row: OutlineRow): Boolean = row.text.contains(wanted, ignoreCase = true) || row.name.contains(wanted, ignoreCase = true)
  val out = ArrayList<OutlineRow>()
  var owner: OutlineRow? = null
  var ownerFits = false
  var ownerAdded = false
  for (row in rows) {
    if (row.depth == 0) {
      owner = row
      ownerFits = fits(row)
      ownerAdded = ownerFits
      if (ownerFits) out += row
    }
    else if (ownerFits || fits(row)) {
      if (!ownerAdded && owner != null) {
        out += owner
        ownerAdded = true
      }
      out += row
    }
  }
  return out
}

/** The title of the structure popup: `Structure · store.go`. */
fun outlineTitle(fileName: String): String = "Structure · " + fileName.substringAfterLast('/')
