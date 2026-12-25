package j3.threads

import kotlinx.serialization.Serializable

/**
 * A message of another thread, or j3's note about one, that waits for the agent of a thread. It is kept until the agent
 * has it, and goes after a restart. The `from` fields say whose it is, as at the sending.
 */
@Serializable
data class WaitingMessage(
  val id: String, val text: String,
  val fromId: String, val fromTitle: String, val fromAgent: String, val fromProject: String,
  /** When it was given to the thread, in epoch milliseconds. */
  val queuedAt: Long,
  val note: Boolean = false,
  /** The agent that it is for; another agent of the thread is not given it. Null for a note. */
  val approvedFor: AgentIdentity? = null,
  /** A Stop of the user keeps it: after a restart it waits, and does not go by itself. */
  val held: Boolean = false,
)

/** The messages of other threads that wait for the agent of a thread. */
val ThreadWaitingMessages: ThreadListFile<WaitingMessage> = ThreadListFile("waiting-messages.json", WaitingMessage.serializer())
