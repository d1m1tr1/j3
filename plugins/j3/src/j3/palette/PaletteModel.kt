package j3.palette

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The rows on show, what they were found for ([asked]; null before the first search came back), and the selected row. */
data class PaletteShown(val asked: PaletteAsk?, val results: PaletteResults, val selected: Int) {
  val current: PaletteItem? get() = results.all.getOrNull(selected)
}

/** What the palette shows at this moment. */
class PaletteModel(scope: CoroutineScope, initial: PaletteAsk, revision: Flow<Long>, private val search: suspend (PaletteAsk) -> PaletteResults) {
  /** What the palette is asked now: the field, the scope tab and the box. */
  val ask = MutableStateFlow(initial)
  private val _shown = MutableStateFlow(PaletteShown(null, PaletteResults(), 0))
  val shown: StateFlow<PaletteShown> = _shown

  init {
    // A new ask (other words, another scope, the box) ends the search for the one before it: typing never waits for a search.
    // The search is also made again when what can be found changed.
    scope.launch {
      ask.combine(revision) { wanted, _ -> wanted }.collectLatest { wanted ->
        val found = search(wanted)
        _shown.update { before ->
          // The same ask again: the selected row stays selected if it is still there.
          val kept = if (before.asked == wanted) before.current?.key?.let { key -> found.all.indexOfFirst { it.key == key } } ?: -1 else -1
          PaletteShown(wanted, found, kept.coerceAtLeast(0))
        }
      }
    }
  }

  /** What the palette's last line says in place of its legend: a row that could not be opened. Over with the next thing asked. */
  val said = MutableStateFlow<String?>(null)

  fun say(line: String) {
    said.value = line
  }

  fun type(query: String) = asks { it.copy(query = query) }

  fun scope(scope: PaletteScope) = asks { it.copy(scope = scope) }

  fun allProjects(on: Boolean) = asks { it.copy(allProjects = on) }

  private fun asks(change: (PaletteAsk) -> PaletteAsk) {
    val before = ask.value
    ask.update(change)
    if (ask.value != before) said.value = null
  }

  fun move(forward: Boolean) {
    _shown.update { it.copy(selected = moveSelection(it.results.all.size, it.selected, forward)) }
  }

  /**
   * The row Enter runs when the palette says [now]: its field, its scope and its box. Null while the rows on show
   * were found for anything else: the row under the selection is then not an answer to what the palette says.
   */
  fun toRun(now: PaletteAsk): PaletteItem? = _shown.value.takeIf { it.asked == now }?.current
}
