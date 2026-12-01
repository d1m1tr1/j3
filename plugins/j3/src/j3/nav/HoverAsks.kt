package j3.nav

/**
 * Which place under the pointer is asked about, one asking at a time: while one runs, the pointer's later places
 * are remembered, the last of them only, and when the asking has answered that place is asked about next, so the
 * line under the pointer is never one of a place it has left, and never missing for the place it rests on.
 * Used from one thread (the UI's).
 */
class HoverAsks {
  /** The place that is being asked about; null while nothing is. */
  private var running: Int? = null

  /** The place the pointer is at now, when an answer for it is wanted; null when it left or the key was let go. */
  private var wanted: Int? = null

  /** The pointer is at [offset] with the key held: the offset to ask about now, or null while an asking runs. */
  fun moved(offset: Int): Int? {
    wanted = offset
    if (running != null) return null
    running = offset
    return offset
  }

  /**
   * The asking for [offset] has answered: whether its answer is to be shown (the pointer has not left the place),
   * and the place to ask about next, null for none.
   */
  fun answered(offset: Int): Pair<Boolean, Int?> {
    if (running != offset) return false to null
    running = null
    val now = wanted
    if (now == offset) return true to null
    if (now == null) return false to null
    running = now
    return false to now
  }

  /** The pointer left, or the key was let go: what runs is not shown, and nothing is asked after it. */
  fun cleared() {
    wanted = null
  }

  /** Whether an asking runs. */
  val pending: Boolean get() = running != null
}
