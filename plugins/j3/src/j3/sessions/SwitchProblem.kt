package j3.sessions

/**
 * Why the agent [agentId] took no message: the one to which the user changed the thread, or, for a kind that is
 * [Kind.ofStart], the agent of any thread. The message is back in the box, and the conversation is kept. [detail] is in
 * the words of j3 with every known secret masked. The words of an agent or of its adapter are never in it. With [inQueue] the
 * message is in the queue, and not in the box.
 * [version] is that of the installed program that did not start, when j3 knows it.
 * [updatesOff]: the program is too old, and its updates are turned off. [messageId]: the message of the queue that did not go.
 */
data class SwitchProblem(val kind: Kind, val agentId: String, val detail: String? = null, val inQueue: Boolean = false, val updatesOff: Boolean = false, val messageId: String? = null, val version: String? = null,
                         /** The program that is too old, when its own command can update it: `Update` runs for this one at [version] alone. */
                         val updates: j3.agents.InstalledProgram? = null) {
  enum class Kind {
    /** It is not signed in. */
    SIGN_IN,

    /** It did not start in time: [detail] is the time it had. */
    TIME,

    /** It did not start: [detail] is the reason when j3 knows one. */
    START,

    /** It has no mode that keeps what the thread holds it to, or did not take it: [detail] is the sentence. */
    MODE,

    /** Another program has the conversation open: the agent's own one in a terminal, or another app (#30). */
    IN_USE,

    /** The agent before it still runs, also the older version of the same agent: [detail] is the name of that one. */
    OLD_AGENT,

    /** Its command was changed in Settings after the user picked it, before its first message or at any time after it. */
    CHANGED,

    /** Its program is not installed. */
    NOT_INSTALLED,

    /** The program that the user located is gone: [detail] is the sentence, with its path. */
    LOCATED_GONE,

    /** Its program is too old for j3: [detail] is the sentence, with both versions. */
    TOO_OLD;

    /** The agent did not start, for a reason that is not the sign-in or the mode. The message comes back in every thread then. */
    val ofStart: Boolean get() = ofProgram || this == START || this == TIME || this == OLD_AGENT || this == IN_USE

    /** There was no program to start. A message of the queue then waits in its place, also after a change of agent. */
    val ofProgram: Boolean get() = this == NOT_INSTALLED || this == LOCATED_GONE || this == TOO_OLD
  }
}
