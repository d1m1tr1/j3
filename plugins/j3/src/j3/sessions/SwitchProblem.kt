package j3.sessions

/**
 * Why the agent [agentId], to which the user changed the thread, took no message. The message is back in the box, and
 * the conversation is still due. [detail] is in the words of j3 with every known secret masked. The words of an agent
 * or of its adapter are never in it. With [inQueue] the message is in the queue, and not in the box.
 */
data class SwitchProblem(val kind: Kind, val agentId: String, val detail: String? = null, val inQueue: Boolean = false) {
  enum class Kind {
    /** It is not signed in. */
    SIGN_IN,

    /** It did not start in time: [detail] is the time it had. */
    TIME,

    /** It did not start: [detail] is the reason when j3 knows one. */
    START,

    /** It has no mode that keeps what the thread holds it to, or did not take it: [detail] is the sentence. */
    MODE,

    /** The agent before it still runs: [detail] is the name of that one. */
    OLD_AGENT,

    /** Its command was changed in Settings after the user picked it, before its first message or at any time after it. */
    CHANGED,
  }
}
