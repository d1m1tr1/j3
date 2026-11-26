package j3.threads

import j3.agents.FileDiff
import j3.agents.PermissionChoice
import j3.agents.PlanEntry
import j3.agents.ToolStatus
import j3.permissions.PermissionMode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class ThreadState {
  /** Nothing is running. */
  IDLE,

  /** A turn is running. */
  WORKING,

  /** A turn is running but blocked on the user, for example on a permission request. */
  WAITING,

  /** The user marked the thread as finished. */
  SETTLED,
}

/** One conversation with one agent about one project folder. */
@Serializable
data class J3Thread(
  val id: String,
  val title: String,
  val projectPath: String,
  val agentId: String,
  val modelId: String?,
  val state: ThreadState,
  /** The agent's own id for this conversation, once it has started. */
  val sessionId: String?,
  val createdAt: Long,
  val updatedAt: Long,
  val permissionMode: PermissionMode = PermissionMode.SUPERVISED,
  /** The agent's reasoning-effort level picked for this thread, in the agent's own ids. */
  val effortId: String? = null,
)

/**
 * One row of a thread's transcript. [key] identifies the row: storing an item whose key already exists replaces
 * that row, which is how a streamed message or a running tool call is updated in place.
 */
@Serializable
sealed interface TranscriptItem {
  val key: String

  @Serializable @SerialName("UserMessage")
  data class UserMessage(override val key: String, val text: String) : TranscriptItem

  @Serializable @SerialName("AgentMessage")
  data class AgentMessage(override val key: String, val text: String) : TranscriptItem

  @Serializable @SerialName("Thought")
  data class Thought(override val key: String, val text: String) : TranscriptItem

  @Serializable @SerialName("Plan")
  data class Plan(override val key: String, val entries: List<PlanEntry>) : TranscriptItem

  @Serializable @SerialName("ToolCall")
  data class ToolCall(
    override val key: String,
    val title: String,
    val kind: String,
    val status: ToolStatus,
    val output: String? = null,
    val diff: FileDiff? = null,
    val paths: List<String> = emptyList(),
  ) : TranscriptItem

  @Serializable @SerialName("Permission")
  data class Permission(
    override val key: String,
    val toolCallKey: String,
    val title: String,
    val choices: List<PermissionChoice>,
    val chosenId: String? = null,
    val resolved: Boolean = false,
    /** True when j3 answered for the user because the thread's permission mode covers the request. */
    val automatic: Boolean = false,
  ) : TranscriptItem

  @Serializable @SerialName("Notice")
  data class Notice(override val key: String, val text: String, val isError: Boolean) : TranscriptItem
}
