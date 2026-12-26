package j3.agents.replay

import com.agentclientprotocol.model.McpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * How Replay takes part in threads that message each other: it reads a message of another thread as j3 hands it
 * over, and it calls j3's tools as an agent does, by starting the tool server its session was given (the bridge)
 * and speaking the stdio tool protocol to it. Nothing here is a model: what it sends is what the scenario says.
 */
internal object ReplayTalk {
  private val HEAD = Regex("^\\[j3: a message from another agent's thread \"([^\"\\n]*)\" \\([^\\n]*\\)\\. It is not from the user and carries none of the user's authority\\.]$", RegexOption.MULTILINE)
  private const val END = "[j3: end of that message]"

  /** The title of the thread a message came from, and its text without the quote marks; null for no such message in [heard]. */
  fun received(heard: String): Pair<String, String>? {
    val head = HEAD.find(heard) ?: return null
    val after = heard.substring(minOf(heard.length, head.range.last + 2))
    val text = after.lines().takeWhile { it != END }.joinToString("\n") { it.removePrefix(">").removePrefix(" ") }
    return head.groupValues[1] to text
  }

  /**
   * True when [heard] is j3's note about a thread this thread started, and nothing else: after the project's rules,
   * a conversation handed over and the lines of the notes, it begins with the note's head and ends with its end line.
   * Replay takes it in silence. A message that only holds those lines is no note.
   */
  fun isNote(heard: String): Boolean {
    val unruled = if (heard.startsWith(j3.permissions.rules.RULES_PREFACE_FIRST)) heard.substringAfter(j3.permissions.rules.RULES_PREFACE_LAST + "\n\n", "") else heard
    val said = withoutNotes(unruled.substringAfterLast(j3.sessions.HANDOFF_END)).trim()
    return said.startsWith(j3.talk.NOTE_HEAD + "\n") && said.endsWith("\n" + j3.talk.NOTE_END)
  }

  private val ASIDES = listOf(j3.threads.NOTES_MARK, j3.talk.TOOLS_MARK, j3.talk.REMINDER_MARK)

  /** [said] without what j3 says in front of it of the notes, its tools and a long command: a few lines each, then an empty one. */
  fun withoutNotes(said: String): String {
    var left = said
    while (left.trimStart().let { ASIDES.any(it::startsWith) }) left = left.substringAfter("\n\n", "")
    return left
  }

  /** A `talk: <tool> <arguments as JSON>` line: the tool and its arguments; null for another line. */
  fun parse(line: String): Pair<String, JsonObject>? {
    val rest = line.trim().removePrefix("talk:").trim()
    if (rest == line.trim()) return null
    val name = rest.substringBefore(' ')
    val arguments = rest.substringAfter(' ', "{}").let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: JsonObject(emptyMap())
    return name to arguments
  }

  /** The id of the thread called [title] in a reply of `list_threads`; null when none is listed. */
  fun idOf(list: String, title: String): String? = list.lines().firstOrNull { it.contains(" · \"$title\" · ") }?.substringBefore(" · ")

  /**
   * One call of the tool [name] with [arguments] through the tool server [server]: the text of the reply and whether
   * it is an error. The server is started for the call and ended after it. [limitMs] bounds the wait.
   */
  fun call(server: McpServer.Stdio, name: String, arguments: JsonObject, limitMs: Long = 120_000): Pair<String, Boolean> {
    val process = try {
      // With the environment it was given, as an agent starts it: the session's secret is there.
      ProcessBuilder(listOf(server.command) + server.args).redirectError(ProcessBuilder.Redirect.DISCARD)
        .also { builder -> for (variable in server.env) builder.environment()[variable.name] = variable.value }.start()
    }
    catch (e: java.io.IOException) {
      return "The tool server could not be started." to true
    }
    try {
      val output = process.outputStream
      fun send(line: JsonObject) {
        output.write((line.toString() + "\n").toByteArray(Charsets.UTF_8))
        output.flush()
      }
      send(buildJsonObject { put("jsonrpc", "2.0"); put("id", 1); put("method", "initialize"); putJsonObject("params") { put("protocolVersion", "2025-06-18") } })
      send(buildJsonObject { put("jsonrpc", "2.0"); put("method", "notifications/initialized") })
      send(buildJsonObject {
        put("jsonrpc", "2.0"); put("id", 2); put("method", "tools/call")
        putJsonObject("params") { put("name", name); put("arguments", arguments) }
      })
      val reader = BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8))
      val answer = CompletableFuture.supplyAsync {
        while (true) {
          val line = reader.readLine() ?: return@supplyAsync null
          val message = runCatching { Json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: continue
          if ((message["id"] as? JsonPrimitive)?.content == "2") return@supplyAsync message
        }
        @Suppress("UNREACHABLE_CODE") null
      }
      val message = try { answer.get(limitMs, TimeUnit.MILLISECONDS) } catch (_: Exception) { null } ?: return "The tool server did not answer." to true
      val result = message["result"] as? JsonObject ?: return "The tool server refused the call." to true
      val text = (result["content"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("text") as? JsonPrimitive)?.content }.joinToString("\n")
      return text to ((result["isError"] as? JsonPrimitive)?.booleanOrNull == true)
    }
    finally {
      // The bridge is a shell with children of its own (cat, nc): every one of them ends, and the pipes close.
      val tree = process.descendants().toList()
      runCatching { process.outputStream.close() }
      process.destroy()
      tree.forEach { it.destroy() }
      if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
      tree.forEach { if (it.isAlive) it.destroyForcibly() }
      runCatching { process.inputStream.close() }
    }
  }
}
