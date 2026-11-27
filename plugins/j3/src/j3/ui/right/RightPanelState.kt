package j3.ui.right

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** The tabs of the panel at the right of the j3 window. */
enum class RightTab(val title: String) { CHANGES("Changes"), FILES("Files"), TERMINAL("Terminal"), DETAILS("Details") }

/** What the right panel shows: the thread in front, its tab, and how many files it changed. */
data class RightPanelState(val threadId: String?, val tab: RightTab, val changesCount: Int, val scratch: Boolean)

/** A tab's title. Changes says how many files changed, when any did. */
fun tabTitle(tab: RightTab, state: RightPanelState): String =
  if (tab == RightTab.CHANGES && state.changesCount > 0) "${tab.title} · ${state.changesCount}" else tab.title

/** The tabs a thread has. A thread with no project has no repository, so no Changes. With no thread, only Details. */
fun tabsFor(state: RightPanelState): List<RightTab> = when {
  state.threadId == null -> listOf(RightTab.DETAILS)
  state.scratch -> RightTab.entries - RightTab.CHANGES
  else -> RightTab.entries
}

/** Remembers the tab of each thread. It is safe to use from several threads at once. */
class RightPanelController {
  private val _selection = MutableStateFlow<Map<String, RightTab>>(emptyMap())

  /** The tab picked for each thread that had one picked. */
  val selection: StateFlow<Map<String, RightTab>> = _selection

  fun select(threadId: String, tab: RightTab) = _selection.update { it + (threadId to tab) }

  /** The tab of [threadId]: the one picked, or Changes. Details for a thread with no project that has no other. */
  fun tabOf(threadId: String, scratch: Boolean = false): RightTab {
    val picked = _selection.value[threadId]
    return when {
      scratch -> picked?.takeIf { it != RightTab.CHANGES } ?: RightTab.DETAILS
      else -> picked ?: RightTab.CHANGES
    }
  }

  private val _changes = MutableStateFlow<Map<String, ChangesChoice>>(emptyMap())

  /** What was picked in the Changes tab of each thread that had something picked. */
  val changes: StateFlow<Map<String, ChangesChoice>> = _changes

  fun choiceOf(threadId: String): ChangesChoice = _changes.value[threadId] ?: ChangesChoice()

  fun choose(threadId: String, change: (ChangesChoice) -> ChangesChoice) = _changes.update { all -> all + (threadId to change(all[threadId] ?: ChangesChoice())) }

  /**
   * Brings [threadId]'s Changes tab up for a file asked for from elsewhere: [path] relative to the thread's folder,
   * measured since the thread started. With no [path], [notice] says why the file is not shown.
   */
  fun showFile(threadId: String, path: String?, notice: String?) {
    choose(threadId) { ChangesChoice(ChangeScope.SINCE_START, path ?: it.selected, notice) }
    select(threadId, RightTab.CHANGES)
  }

  private val _files = MutableStateFlow<Map<String, String>>(emptyMap())

  /** The file picked in the Files tab of each thread that had one picked, as a path from the top of the thread's folder. */
  val files: StateFlow<Map<String, String>> = _files

  fun fileOf(threadId: String): String? = _files.value[threadId]

  fun pickFile(threadId: String, path: String) = _files.update { it + (threadId to path) }

  /** Forgets every thread that is not among [threadIds]. */
  fun retain(threadIds: Set<String>) {
    _files.update { all -> if (all.keys.all { it in threadIds }) all else all.filterKeys { it in threadIds } }
    _selection.update { all -> if (all.keys.all { it in threadIds }) all else all.filterKeys { it in threadIds } }
    _changes.update { all -> if (all.keys.all { it in threadIds }) all else all.filterKeys { it in threadIds } }
  }
}

/** The panel's state for the thread in front, with [changes] files changed. */
fun rightPanelState(threadId: String?, scratch: Boolean, changes: Int, controller: RightPanelController): RightPanelState =
  if (threadId == null) RightPanelState(null, RightTab.DETAILS, 0, false)
  else RightPanelState(threadId, controller.tabOf(threadId, scratch), if (scratch) 0 else changes, scratch)
