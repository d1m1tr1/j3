package j3.agents.replay

import com.agentclientprotocol.model.ContentBlock
import com.agentclientprotocol.model.PlanEntry
import com.agentclientprotocol.model.PlanEntryPriority
import com.agentclientprotocol.model.PlanEntryStatus
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.ToolCallContent
import com.agentclientprotocol.model.ToolCallId
import com.agentclientprotocol.model.ToolCallStatus
import com.agentclientprotocol.model.ToolKind

/** One thing the Replay agent does during a turn. */
internal sealed interface ReplayStep {
  data class Send(val update: SessionUpdate) : ReplayStep

  /** Asks the user; continues with [allowed] or [refused]. */
  data class Ask(val toolCallId: String, val title: String, val allowed: List<ReplayStep>, val refused: List<ReplayStep>) : ReplayStep
}

/** Recorded turns. A scenario is picked by the text of the prompt; anything unknown plays [showcase]. */
internal object ReplayScenarios {
  fun byPrompt(prompt: String): List<ReplayStep> = when (prompt.trim().lowercase()) {
    "long" -> long
    else -> showcase
  }

  private fun message(text: String, chunks: Int): List<ReplayStep> {
    val size = (text.length + chunks - 1) / chunks
    return text.chunked(size).map { ReplayStep.Send(SessionUpdate.AgentMessageChunk(ContentBlock.Text(it))) }
  }

  private fun planEntry(text: String, done: Boolean) =
    PlanEntry(text, PlanEntryPriority.MEDIUM, if (done) PlanEntryStatus.COMPLETED else PlanEntryStatus.PENDING)

  /** Every kind of thing the chat has to render: a thought, a plan, tool calls, a file edit, an approval and markdown. */
  val showcase: List<ReplayStep> = listOf(
    ReplayStep.Send(SessionUpdate.AgentThoughtChunk(ContentBlock.Text("Looking at the project."))),
    ReplayStep.Send(SessionUpdate.PlanUpdate(listOf(planEntry("Read hello.txt", false), planEntry("Say hello", false)))),
    ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("read-1"), "Read src/hello.txt", ToolKind.READ, ToolCallStatus.PENDING)),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(
      ToolCallId("read-1"), status = ToolCallStatus.COMPLETED,
      content = listOf(ToolCallContent.Content(ContentBlock.Text("hi"))),
    )),
    ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("edit-1"), "Edit src/hello.txt", ToolKind.EDIT, ToolCallStatus.PENDING)),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(
      ToolCallId("edit-1"), status = ToolCallStatus.COMPLETED,
      content = listOf(ToolCallContent.Diff("src/hello.txt", newText = "hello", oldText = "hi")),
    )),
    ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("run-1"), "Run echo hello", ToolKind.EXECUTE, ToolCallStatus.PENDING)),
    ReplayStep.Ask(
      toolCallId = "run-1",
      title = "Run `echo hello`?",
      allowed = listOf(
        ReplayStep.Send(SessionUpdate.ToolCallUpdate(
          ToolCallId("run-1"), status = ToolCallStatus.COMPLETED,
          content = listOf(ToolCallContent.Content(ContentBlock.Text("hello"))),
        )),
      ) + message("Done. **hello.txt** now says hello.", 6),
      refused = listOf(
        ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId("run-1"), status = ToolCallStatus.FAILED)),
      ) + message("Skipped the command.", 2),
    ),
  )

  /** A long answer in many small pieces, for testing stop and scrolling. */
  val long: List<ReplayStep> = List(200) { ReplayStep.Send(SessionUpdate.AgentMessageChunk(ContentBlock.Text("word "))) }
}
