package j3.agents.acp

import com.agentclientprotocol.model.ContentBlock
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.ToolCallContent
import com.agentclientprotocol.model.ToolCallStatus
import j3.sessions.cleanOutput
import j3.threads.OUTPUT_MAX_CHARS
import j3.threads.capOutput
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * Some agents send what a command prints, and its exit code, beside the call as for a terminal: in the `_meta` of the updates. Codex's
 * adapter does so for each client that names no other way, as j3 does.
 */

private fun JsonElement?.named(name: String): JsonObject? = (this as? JsonObject)?.get(name) as? JsonObject

/** The piece of output in the [meta] of an update, to be added to those before; null when it has none. All of it when nothing was sent while the command ran. */
internal fun outputPiece(meta: JsonElement?): String? =
  (meta.named("terminal_output_delta")?.get("data") as? JsonPrimitive)?.takeIf { it.isString }?.content

/** The exit code that stands in the [meta] of an update, and not in its raw output. Null when it is not known. */
internal fun terminalExit(meta: JsonElement?): Int? = exitCode(meta.named("terminal_exit"))

/**
 * Makes ordinary updates of those that carry output and exit code as for a terminal, so that every command is read in one way after it.
 * The pieces are kept until the command ends and go with its end, as the output of a command does that is sent whole: one update for a
 * command, however many pieces it had. What an agent says in the content itself goes before them.
 */
internal class TerminalOutput {
  /** What one command printed. Of a very long one its start and its end are kept, and how much is missing between them. */
  private class Printed {
    private val head = StringBuilder()
    private val tail = StringBuilder()
    private var missing = 0

    fun add(piece: String) {
      val first = piece.take(OUTPUT_MAX_CHARS - head.length)
      head.append(first)
      tail.append(piece, first.length, piece.length)
      // Cut seldom, and by much: not at each piece.
      if (tail.length > 2 * OUTPUT_MAX_CHARS) {
        val cut = tail.length - OUTPUT_MAX_CHARS
        tail.delete(0, cut)
        missing += cut
      }
    }

    /** Without the colours and the like of a terminal, as [cleanOutput] takes them out everywhere. */
    fun text(): String? = (head.toString() + tail).let { cleanOutput(if (missing == 0) it else capOutput(it, missing)) }.trimEnd('\n').takeIf { it.isNotBlank() }
  }

  private val printed = HashMap<String, Printed>()
  /** The commands of this turn that ended: what comes for one after that is not a new output. */
  private val ended = HashSet<String>()

  /** A new turn. A command that goes on from the one before is not read here any more. */
  @Synchronized
  fun clear() {
    printed.clear()
    ended.clear()
  }

  /** [update] as an ordinary one; null when it was a piece and nothing else. */
  @Synchronized
  fun plain(update: SessionUpdate): SessionUpdate? = when (update) {
    is SessionUpdate.ToolCall -> {
      val id = update.toolCallId.value
      printed -= id
      ended -= id
      val (content, raw) = read(id, update._meta, update.status, update.content, update.rawOutput)
      if (content == update.content && raw == update.rawOutput) update else update.copy(content = content.orEmpty(), rawOutput = raw)
    }
    is SessionUpdate.ToolCallUpdate -> {
      val (content, raw) = read(update.toolCallId.value, update._meta, update.status, update.content, update.rawOutput)
      when {
        content == update.content && raw == update.rawOutput -> update.takeUnless { outputPiece(it._meta) != null && saysNothing(it) }
        else -> update.copy(content = content, rawOutput = raw)
      }
    }
    else -> update
  }

  private fun saysNothing(update: SessionUpdate.ToolCallUpdate): Boolean =
    update.status == null && update.title == null && update.kind == null && update.content == null && update.locations == null && update.rawInput == null && update.rawOutput == null

  /** The content and the raw output of an update of the call [id], with what [meta] adds to them. */
  private fun read(id: String, meta: JsonElement?, status: ToolCallStatus?, content: List<ToolCallContent>?, raw: JsonElement?): Pair<List<ToolCallContent>?, JsonElement?> {
    val piece = outputPiece(meta)
    if (!piece.isNullOrEmpty() && id !in ended) printed.getOrPut(id, ::Printed).add(piece)
    var text: String? = null
    if (status == ToolCallStatus.COMPLETED || status == ToolCallStatus.FAILED) {
      ended += id
      text = printed.remove(id)?.text()
    }
    val said = content.orEmpty().any { ((it as? ToolCallContent.Content)?.content as? ContentBlock.Text)?.text?.isNotEmpty() == true }
    val exit = if (raw == null || raw is JsonObject) terminalExit(meta).takeIf { exitCode(raw) == null } else null
    return (if (text == null || said) content else content.orEmpty() + ToolCallContent.Content(ContentBlock.Text(text))) to
      (if (exit == null) raw else JsonObject((raw as? JsonObject).orEmpty() + ("exit_code" to JsonPrimitive(exit))))
  }
}
