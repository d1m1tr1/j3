package j3.code

private const val QUERY_MAX = 100
private const val NAME_MAX = 200
private const val BUCKET_MAX = 10_000
private const val RANKS = 4

/** How well [name] answers [query]: 0 the same name in any case, 1 it starts with it, 2 the query runs along the starts of its words, 3 it holds it; -1 not at all. */
internal fun symbolRank(name: String, query: String): Int {
  if (name.length > NAME_MAX || name.length < query.length) return -1
  if (name.regionMatches(0, query, 0, query.length, ignoreCase = true)) return if (name.length == query.length) 0 else 1
  if (humps(name, query)) return 2
  return if (name.contains(query, ignoreCase = true)) 3 else -1
}

/**
 * Whether [query] runs along the starts of the words of [name] (`resAl` and `RA` along `resolveAlias`): each of its
 * characters is the start of a word (the first character, a capital after a small letter, what follows `_`) or
 * follows the character matched before it.
 */
private fun humps(name: String, query: String): Boolean {
  var i = 0
  var running = false
  for (j in name.indices) {
    if (i == query.length) break
    val c = name[j]
    val starts = j == 0 || name[j - 1] == '_' || (c.isUpperCase() && !name[j - 1].isUpperCase()) || (c.isLetter() && name[j - 1].isDigit())
    if ((starts || running) && c.equals(query[i], ignoreCase = true)) {
      i++
      running = true
    }
    else running = false
  }
  return i == query.length
}

private fun symbol(decl: Decl): Boolean =
  decl.kind != SymbolKind.FIELD && !madeUp(decl.name) && decl.name != "default" && !decl.name.startsWith("$") && !(decl.owner != null && madeUp(decl.owner))

/**
 * The symbols of [views] that answer [query], at most [limit]: the names of the file level and the methods and
 * constants of types (no fields, no variables of PHP, nothing local, nothing vendored). The same name first, then
 * the names that start with it, then those it runs along the word starts of, then those that hold it; within each,
 * the first root's before the next one's, the folders nearest to the file [from] first, then by path and place.
 * The time taken is in proportion to the names of the index.
 */
fun searchSymbols(views: List<IndexView>, query: String, limit: Int = 20, from: String? = null): List<Target> {
  val wanted = query.trim()
  if (wanted.isEmpty() || wanted.length > QUERY_MAX || limit <= 0) return emptyList()
  // The names of each root by how well they answer, so that only the best are turned into places.
  val ranked = Array(RANKS) { Array(views.size) { ArrayList<String>() } }
  for ((index, view) in views.withIndex()) {
    for (name in view.names()) {
      val rank = symbolRank(name, wanted)
      if (rank >= 0) ranked[rank][index] += name
    }
  }
  val out = ArrayList<Target>()
  for (rank in 0 until RANKS) {
    for ((index, view) in views.withIndex()) {
      val bucket = ArrayList<Target>()
      names@ for (name in ranked[rank][index]) {
        for (target in view.named(name)) {
          if (!symbol(target.decl)) continue
          if (bucket.size >= BUCKET_MAX) break@names
          bucket += target
        }
      }
      val ordered = if (from != null && index == 0) nearestFirst(from, bucket, view.root) else bucket.sortedWith(compareBy({ it.relative }, { it.decl.start }))
      for (target in ordered) {
        if (out.size >= limit) return out
        out += target
      }
    }
    if (out.size >= limit) return out
  }
  return out
}

/** A symbol as the palette shows it: its [kind] word, its [name] with its type before it (`Store.Resolve`), the [repository]'s name and the [place] in it. */
data class SymbolRow(val kind: String, val name: String, val repository: String, val place: String, val target: Target)

fun symbolRow(target: Target): SymbolRow {
  val decl = target.decl
  val name = if (memberOfType(decl)) "${decl.owner}.${decl.name}" else decl.name
  return SymbolRow(kindWord(decl.kind), name, target.root.trimEnd('/').substringAfterLast('/'), placeOf(target), target)
}

/** Where a declaration is, as it is shown: `store/store.go:41`. */
fun placeOf(target: Target): String = "${target.relative}:${target.decl.line}"

/**
 * The hover line: the declaration's own first line as written, without its body, cut at 200 characters, and its
 * place (`func (s *Store) lookup(id string) (*Link, error) · store/store.go:63`). A declaration of another root than
 * [ownRoot] has its repository's name before the place. No documentation, no inferred types.
 */
fun hoverText(target: Target, ownRoot: String? = null): String {
  val line = headShown(target.decl, langOf(target.relative))
  val repository = if (ownRoot != null && ownRoot != target.root) target.root.trimEnd('/').substringAfterLast('/') + " › " else ""
  return "$line · $repository${placeOf(target)}"
}
