package j3.code

import org.junit.jupiter.api.Assertions.assertEquals

/** A symbol of a usages table: the name [on] inside the first [at] of [file], which must click to one declaration; and how many usages of it are [certain] and how many [byName]. */
internal data class U(val file: String, val at: String, val on: String, val certain: Int, val byName: Int)

private val INSIDE_WORDS = setOf("this", "\$this", "self", "Self", "static", "parent")

/** The offset of the [column] (from 1) of the [line] (from 1) of [text]. */
internal fun offsetAt(text: String, line: Int, column: Int): Int {
  var at = 0
  repeat(line - 1) { at = text.indexOf('\n', at) + 1 }
  return at + column - 1
}

/**
 * Runs a usages table and holds every answer against the click itself: a certain usage, clicked, must go to the
 * symbol and nowhere else (a wrong certain one fails the test); a usage by name must click to a list that holds the
 * symbol; and no use in any file of [texts] (root to path to text) that clicks to the symbol may be missing. The
 * counts of each row are what was read off the fixture. Prints the table's line.
 */
internal fun runUsages(
  lang: String, views: List<IndexView>, rows: List<U>, texts: Map<String, Map<String, String>>, parser: LanguageParser, rules: CrossFile,
  parserOf: ((String) -> LanguageParser)? = null,
) {
  val home = views.first()
  val wide = IndexLimits(maxCandidates = 100_000)
  fun same(a: Target, b: Target) = a.root == b.root && a.relative == b.relative && a.decl == b.decl
  fun viewsFrom(root: String) = listOf(views.first { it.root == root }) + views.filter { it.root != root }
  val parsed = HashMap<Pair<String, String>, FileSymbols>()
  fun symbolsOf(root: String, path: String) = parsed.getOrPut(root to path) { (parserOf?.invoke(path) ?: parser).parse(texts.getValue(root).getValue(path), path) }
  var certain = 0
  var byName = 0
  var wrong = 0
  var missed = 0
  val problems = ArrayList<String>()
  for ((index, row) in rows.withIndex()) {
    val text = texts.getValue(home.root).getValue(row.file)
    val found = resolve(views, row.file, symbolsOf(home.root, row.file), offsetOf(text, row.at, row.on), rules, IndexLimits())
    if (found !is Resolution.Exact) {
      problems += "row $index (${row.file} '${row.at}' on '${row.on}') does not click to one declaration: ${describe(found)}"
      continue
    }
    val clicked = found.target
    val result = usages(views, clicked, { rules })
    // A click on `this` lands on the mark at its class's start: what is searched then is the class.
    val inside = clicked.decl.kind == SymbolKind.PARAMETER && clicked.decl.name in INSIDE_WORDS
    val target = if (!inside) clicked
    else Target(clicked.root, clicked.relative, symbolsOf(clicked.root, clicked.relative).decls.first { it.start == clicked.decl.start && it.kind != SymbolKind.PARAMETER && it.kind != SymbolKind.IMPORT })
    val seen = HashSet<Triple<String, String, Int>>()
    for (group in result.groups) for (hit in group.hits) {
      val body = texts.getValue(hit.root).getValue(hit.relative)
      val offset = offsetAt(body, hit.line, hit.column)
      seen += Triple(hit.root, hit.relative, offset)
      val where = "row $index ${target.decl.name}: ${hit.relative}:${hit.line}:${hit.column}"
      val written = hit.text.substring(hit.match.first, hit.match.last + 1)
      if (!body.startsWith(written, offset) || written.isEmpty()) problems += "$where: the match '$written' is not what stands there"
      if (hit.text.trim() != body.lines()[hit.line - 1].trim()) problems += "$where: the text '${hit.text}' is not the line"
      if (group.certain != hit.certain || group.root != hit.root || group.relative != hit.relative) problems += "$where: in a group that is not its own"
      val back = resolve(viewsFrom(hit.root), hit.relative, symbolsOf(hit.root, hit.relative), offset, rules, wide)
      if (hit.certain) {
        if (!(back is Resolution.Exact && same(back.target, target))) {
          wrong++
          problems += "$where: WRONG CERTAIN, the click gives ${describe(back)}"
        }
      }
      else if (!(back is Resolution.Candidates && back.targets.any { same(it, target) })) problems += "$where: by name, yet the click gives ${describe(back)}"
    }
    for (view in views) for (path in view.paths()) {
      if (!sameFamily(langOf(path), langOf(target.relative))) continue
      val symbols = symbolsOf(view.root, path)
      for (use in symbols.uses) {
        if (view.root == target.root && path == target.relative && use.start == target.decl.start) continue
        // The words a class is meant by from inside (`this`, `self`) are not listed among its usages.
        if (use.name in INSIDE_WORDS) continue
        val back = resolve(viewsFrom(view.root), path, symbols, use.start, rules, wide)
        val means = (back is Resolution.Exact && same(back.target, target)) || (back is Resolution.Candidates && back.targets.any { same(it, target) })
        val listed = Triple(view.root, path, use.start) in seen
        if (means && !listed) {
          missed++
          problems += "row $index ${target.decl.name}: MISSED ${use.name} at $path:${use.start}, the click gives ${describe(back)}"
        }
        if (!means && listed) problems += "row $index ${target.decl.name}: ${use.name} at $path:${use.start} is listed, yet the click gives ${describe(back)}"
      }
    }
    certain += result.certain
    byName += result.byName
    println("j3 nav usage-row $lang $index ${result.certain} ${result.byName}")
    if (result.certain != row.certain || result.byName != row.byName) {
      problems += "row $index (${row.file} '${row.at}' on '${row.on}'): ${result.certain} certain and ${result.byName} by name, wanted ${row.certain} and ${row.byName}"
    }
    if (result.shown != result.total || result.cut) problems += "row $index: ${result.shown} shown of ${result.total}"
  }
  println("j3 nav usages $lang: ${rows.size} symbols, $certain certain, $byName by name, $wrong wrong certain, $missed missed")
  assertEquals(emptyList<String>(), problems)
}
