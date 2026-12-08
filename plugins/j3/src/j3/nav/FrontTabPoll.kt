package j3.nav

/**
 * One look of the poll that keeps the index of the front root fresh. While the application is not active the look
 * does nothing: the user is in another program, and the return of the focus reads every root again.
 * A file that changes while the application is active, with no turn, is still seen: scripts and git change files too.
 */
internal class FrontTabPoll(
  private val active: () -> Boolean,
  private val frontFile: () -> String?,
  private val shown: (String) -> Unit,
) {
  /** True when the front file was handed on. */
  fun look(): Boolean {
    if (!active()) return false
    val path = frontFile() ?: return false
    shown(path)
    return true
  }
}
