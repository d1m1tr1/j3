package j3.ui.chat

/** What [SubmitGate.submit] did with a writing of the prompt. */
internal enum class Passed {
  /** The writing left as a message. */
  SENT,

  /** The gate let it through and nothing took it: the writing can be sent again. */
  NOTHING,

  /** The tab of the view closed. */
  CLOSED,

  /** This writing left before: it does not leave twice. */
  ALREADY_SENT,

  /** The prompt was written again since: the writing is not what the box holds. */
  NOT_CURRENT,
}

/**
 * The one way a writing of the prompt leaves a view. A press of Send and a start by itself both name the writing
 * they saw, by its revision. Whether the tab is open, which writing left last and the handing over are one step.
 * [current] gives the revision of the writing the box holds now.
 */
internal class SubmitGate(private val current: () -> Long) {
  private val lock = Any()
  private var open = true
  private var consumedRevision = NO_REVISION

  /** The tab closed: nothing leaves from now on. A message that is leaving at this moment has left when this returns. */
  fun close() {
    synchronized(lock) { open = false }
  }

  /**
   * Hands the writing [revision] over with [hand], which says whether anything took it. [hand] runs only for an open
   * tab and for the writing that the box holds and that did not leave before. It runs in the gate: it reads no file.
   */
  fun submit(revision: Long, hand: () -> Boolean): Passed = synchronized(lock) {
    when {
      !open -> Passed.CLOSED
      revision == consumedRevision -> Passed.ALREADY_SENT
      revision != current() -> Passed.NOT_CURRENT
      else -> {
        val before = consumedRevision
        consumedRevision = revision
        var sent = false
        try {
          sent = hand()
        }
        finally {
          if (!sent) consumedRevision = before
        }
        if (sent) Passed.SENT else Passed.NOTHING
      }
    }
  }

  private companion object {
    const val NO_REVISION = -1L
  }
}
