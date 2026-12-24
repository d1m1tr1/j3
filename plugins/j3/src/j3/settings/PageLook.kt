package j3.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The states that a page of the settings shows. With the [stored] programs these are the app's. With any other the page has
 * states of its own ([own]), which end with it: no thread, no picker and no other page sees what they say. For the UI
 * thread alone.
 */
internal class PageLook(
  private val stored: () -> List<AgentProgram>,
  /** The programs as they were stored when the page read them: what differs from these is an edit of the page. */
  private val opened: () -> List<AgentProgram>,
  /** Makes states for the programs, which begin with what the ones before know. Null: with what the app knows. */
  private val make: (programs: List<AgentProgram>, before: AgentStates?) -> AgentStates,
) {
  /** Null while the app's states are shown. */
  var own: AgentStates? by mutableStateOf(null)
    private set

  /** What the page looks with, as long as it holds an edit; null before the first one. */
  private var looksWith: List<AgentProgram>? = null

  /** The page looks for its agents with [programs]. */
  fun with(programs: List<AgentProgram>) {
    looksWith = programs
    val now = stored()
    val wanted = editedPrograms(now, opened(), programs)
    if (wanted.toSet() == now.toSet()) return end()
    val before = own
    if (before?.held?.toSet() == wanted.toSet()) return
    val made = make(wanted, before)
    own = made
    before?.close()
    // Those whose program is another one now, or whose question ran.
    made.refresh(unasked = true)
  }

  /** Another window can have stored programs: the page shows those that it did not change itself. */
  fun storedChanged() {
    looksWith?.let(::with)
  }

  /** The page holds no edit any more, and shows what the app knows. What its own states found is dropped with them. */
  fun showStored() {
    looksWith = null
    end()
  }

  private fun end() {
    own?.close()
    own = null
  }
}
