package j3.code

/** Why a click gives a list: several real declarations, names found by name alone, or one name under build conditions. */
enum class ListReason { DECLARATIONS, BY_NAME, VARIANTS }

private fun folder(relative: String): String = relative.substringBeforeLast('/', "")

/**
 * Why [found] is a list. By name when the type of what stands before the name is not known. Build variants when the
 * language's rules gave one name declared in several files of one folder (Go's `open` of `file_linux.go` and
 * `file_darwin.go`), or said by the rules themselves to be one declaration under several build conditions (Swift's
 * `#if`). Else several declarations.
 */
fun listReason(found: Resolution.Candidates): ListReason {
  if (found.byName) return ListReason.BY_NAME
  if (found.variants) return ListReason.VARIANTS
  val targets = found.targets
  if (targets.size < 2) return ListReason.DECLARATIONS
  val first = targets[0]
  val one = targets.all {
    it.decl.name == first.decl.name && it.decl.kind == first.decl.kind && it.decl.owner == first.decl.owner && it.root == first.root && folder(it.relative) == folder(first.relative)
  }
  return if (one && targets.mapTo(HashSet()) { it.relative }.size == targets.size) ListReason.VARIANTS else ListReason.DECLARATIONS
}

/** The title of the list: `Declarations of expire · 3`, `By name: expire · 3`, `In other build variants: expire · 3`; with ` · first 50` when not all are shown. */
fun listTitle(found: Resolution.Candidates): String {
  val base = when (listReason(found)) {
    ListReason.DECLARATIONS -> "Declarations of ${found.name}"
    ListReason.BY_NAME -> "By name: ${found.name}"
    ListReason.VARIANTS -> "In other build variants: ${found.name}"
  }
  val counted = "$base · ${grouped(found.total)}"
  return if (found.total > found.targets.size) "$counted · first ${grouped(found.targets.size)}" else counted
}

/** The line under a list found by name; null for any other list. */
fun listFooter(found: Resolution.Candidates): String? =
  if (listReason(found) == ListReason.BY_NAME) "found by name: the type is not known here" else null

/**
 * A row of the list: the [kind] word, the declaring line without its body ([head]), the [place] (`store/store.go:88`),
 * the [repository]'s name when it is another root than the clicked file's, and whether it lies in a [vendored] or installed package.
 */
data class CandidateRow(val kind: String, val head: String, val place: String, val repository: String?, val vendored: Boolean, val target: Target)

fun candidateRow(target: Target, ownRoot: String?): CandidateRow = CandidateRow(
  kindWord(target.decl.kind), headShown(target.decl, langOf(target.relative)), placeOf(target),
  if (ownRoot != null && ownRoot != target.root) target.root.trimEnd('/').substringAfterLast('/') else null, vendoredMark(target), target,
)

/** `fmt is defined outside the project`. */
fun outsideLine(what: String): String = "$what is defined outside the project"

/** `Still indexing · 62%`: never 100 while it is still said. */
fun stillIndexingLine(done: Int, total: Int): String {
  val percent = if (total <= 0 || done <= 0) 0 else minOf(99L, (done.toLong() * 100 + total / 2) / total)
  return "Still indexing · $percent%"
}

const val NOT_FOUND_LINE: String = "Not found in this project"

/** `lookup is no longer in store.go`: what [relocate] not finding the target is said as. */
fun goneLine(target: Target): String = "${target.decl.name} is no longer in ${target.relative.substringAfterLast('/')}"

/** Whether the target lies in a vendored or installed package inside the repository: its tab is marked `vendored`. */
fun vendoredMark(target: Target): Boolean = vendoredPath(target.relative)
