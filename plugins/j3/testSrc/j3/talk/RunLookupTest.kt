package j3.talk

import j3.agents.AgentEvent
import j3.agents.ToolStatus
import j3.threads.J3Thread
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.TranscriptReducer
import j3.withTempHome
import j3.worktrees.gitRepo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class RunLookupTest {
  private val thread = J3Thread("self", "Here", "/project", "codex", null, sessionId = null, createdAt = 1, updatedAt = 1)
  private val call = TranscriptItem.ToolCall("a", "Terminal", "execute", ToolStatus.DONE, command = "npm test", exitCode = 0)

  private fun lookup(items: List<TranscriptItem>, arg: String = "{}", name: String = TOOL_LIST_RUNS): JsonObject {
    val result = runLookup(thread, items, name, Json.parseToJsonElement(arg).jsonObject) { it.replace("privateWord", "[secret]") }
    assertEquals(JsonPrimitive(false), result["isError"], result.toString())
    return Json.parseToJsonElement(result.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content).jsonObject
  }

  private fun first(items: List<TranscriptItem>) = lookup(items).getValue("runs").jsonArray.first().jsonObject

  @Test
  fun pagesCountOnlyRecognizedCommands() {
    val items = listOf(call, call.copy(key = "b", command = "cat secrets"), call.copy(key = "c", command = "go build"))
    val page = lookup(items, """{"limit":1}""")
    assertEquals(JsonPrimitive(1), page["next_offset"])
    assertEquals(JsonPrimitive("go build"), page.getValue("runs").jsonArray.single().jsonObject["target"])
    assertEquals(first(listOf(call)), lookup(items, """{"offset":1}""").getValue("runs").jsonArray.single().jsonObject)
    assertTrue(lookup(listOf(call.copy(command = "", title = "npm test"))).getValue("runs").jsonArray.isEmpty())
  }

  @Test
  fun backgroundStatusOverridesTheLaunchReceipt() {
    val row = TranscriptItem.Background("b", "id", "a", "npm test", "/private", 1)
    fun outcome(state: String) = first(listOf(call, row.copy(state = state))).getValue("outcome").jsonPrimitive.content
    assertEquals("running", outcome("running"))
    assertEquals("cancelled", outcome("stopped"))
    assertEquals("unknown", outcome("gone"))
    assertEquals("failed", outcome("failed"))
  }

  @Test
  fun persistedResultUsesTheObservedNestedRevisionAndNoRawTail() = withTempHome { root ->
    val dir = gitRepo(root.resolve("platform"))
    val command = "cd platform && ./tests.cmd --module intellij.j3.tests"
    val revision = checkNotNull(runHead(root.toString(), command))
    assertEquals(j3.changes.ChangesReader().head(dir.toString()), revision)
    assertNull(runHead(dir.toString(), "cd .. && npm test"))
    val reducer = TranscriptReducer(1)
    val start = AgentEvent.ToolCallStarted("one", "Run", "execute", command = command)
    reducer.apply(start, runRevision = revision)
    val ended = reducer.apply(AgentEvent.ToolCallUpdated("one", ToolStatus.FAILED, null, null, null, exitCode = 1)) as TranscriptItem.ToolCall
    val tail = "privateWord\nj3.Example#broken :: [FAILED]\nResults: 3 tests, 2 passed, 1 failed, 0 skipped"
    val saved = ended.copy(runEvidence = runEvidence(ended, tail))
    val store = ThreadStore()
    val id = store.create(root.toString(), "codex", null, "Run").id
    assertTrue(store.appendFlushed(id, saved))
    val items = ThreadStore().transcript(id)
    assertFalse(items.toString().contains("privateWord"))
    val key = first(items).getValue("run_id")
    val result = lookup(items, """{"run_id":$key}""", TOOL_RUN_RESULT)
    assertEquals(JsonPrimitive(revision), result["revision"])
    assertEquals(JsonPrimitive(1), result.getValue("counts").jsonObject["failed"])
    assertEquals(JsonPrimitive("j3.Example#broken"), result.getValue("failures").jsonArray.single())
  }

  @Test
  fun directoryLinksCannotSelectAnotherCheckout() = withTempHome { root ->
    val dir = Files.createDirectory(root.resolve("inside"))
    val other = gitRepo(root.resolve("outside"))
    val link = runCatching { Files.createSymbolicLink(dir.resolve("linked"), other) }.getOrNull() ?: return@withTempHome
    assertNull(runHead(dir.toString(), "cd ${link.fileName} && npm test"))
  }
}
