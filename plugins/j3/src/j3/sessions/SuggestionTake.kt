package j3.sessions

/**
 * A suggestion that the user took into the box and did not change, on its way as a message. [offered] is
 * [ThreadSession.offers] as it was when the suggestion was offered. The session takes the message only while that has not
 * moved: once a turn began, a card came or another message waits, the words were not meant for this moment any more.
 */
class SuggestionTake(val offered: Long) {
  /** The session refused it for that reason: nothing was sent, and the words leave the box. */
  @Volatile var withdrawn: Boolean = false
}
