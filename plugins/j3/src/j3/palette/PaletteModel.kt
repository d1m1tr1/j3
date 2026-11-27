package j3.palette

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The rows on show, the query they were found for (null before the first search came back), and the selected row. */
data class PaletteShown(val query: String?, val results: PaletteResults, val selected: Int) {
  val current: PaletteItem? get() = results.all.getOrNull(selected)
}

/** What the palette shows at this moment. */
class PaletteModel(scope: CoroutineScope, initialQuery: String, revision: Flow<Long>, private val search: suspend (String) -> PaletteResults) {
  val query = MutableStateFlow(initialQuery)
  private val _shown = MutableStateFlow(PaletteShown(null, PaletteResults(), 0))
  val shown: StateFlow<PaletteShown> = _shown

  init {
    // A new query ends the search for the one before it: typing never waits for a search.
    // The search is also made again when what can be found changed.
    scope.launch {
      query.combine(revision) { wanted, _ -> wanted }.collectLatest { wanted ->
        val found = search(wanted)
        _shown.update { before ->
          // The same query again: the selected row stays selected if it is still there.
          val kept = if (before.query == wanted) before.current?.key?.let { key -> found.all.indexOfFirst { it.key == key } } ?: -1 else -1
          PaletteShown(wanted, found, kept.coerceAtLeast(0))
        }
      }
    }
  }

  fun move(forward: Boolean) {
    _shown.update { it.copy(selected = moveSelection(it.results.all.size, it.selected, forward)) }
  }

  /**
   * The row Enter runs when the field says [typed]. Null while the rows on show were found for another query:
   * the row under the selection is then not an answer to what the user typed.
   */
  fun toRun(typed: String): PaletteItem? = _shown.value.takeIf { it.query == typed }?.current
}
