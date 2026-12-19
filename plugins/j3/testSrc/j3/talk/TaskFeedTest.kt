package j3.talk

import j3.threads.TranscriptItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.UUID

class TaskFeedTest {
  private val start = JsonObject(emptyMap())

  private fun id(index: Int) = UUID(0, index.toLong()).toString()
  private fun after(index: Int) = buildJsonObject { put("after", id(index)) }
  private fun notice(index: Int, worker: Int = index, turn: Int = 1): TranscriptItem.Notice {
    val sender = "worker-$worker"
    val record = buildJsonObject {
      put("id", id(index))
      put("senderId", sender)
      put("turn", turn)
      put("at", 100L)
      put("report", buildJsonObject {
        put("requestId", "request-$index")
        put("task", "Settings")
        put("state", "ready_for_review")
        put("summary", "Changed the tabs")
      })
    }
    return TranscriptItem.Notice("talk-report-${id(index)}", "Report", false, link = sender, taskReport = record)
  }

  private fun JsonObject.ids() = getValue("reports").jsonArray.map { it.jsonObject.getValue("id") }

  @Test
  fun sixWorkersAndAFollowUpSurviveRestartInTranscriptOrder() {
    val items = (1..6).map { notice(it) }
    val first = taskUpdates(items, start)!!
    assertEquals((1..5).map { JsonPrimitive(id(it)) }, first.ids())
    assertEquals(JsonPrimitive(true), first["hasMore"])
    assertEquals(JsonPrimitive("agent"), first["authority"])
    assertEquals(JsonPrimitive(id(5)), first["nextAfter"])
    val restored = items.map { Json.decodeFromString(TranscriptItem.serializer(), Json.encodeToString(TranscriptItem.serializer(), it)) }
    val later = restored + notice(7, worker = 2, turn = 3)
    val second = taskUpdates(later, after(5))!!
    assertEquals(listOf(JsonPrimitive(id(6)), JsonPrimitive(id(7))), second.ids())
    val followUp = second.getValue("reports").jsonArray.last().jsonObject
    assertEquals(JsonPrimitive("worker-2"), followUp["senderId"])
    assertEquals(JsonPrimitive(3), followUp["turn"])
    assertEquals(JsonPrimitive(false), second["hasMore"])
    assertEquals(JsonPrimitive(id(7)), second["nextAfter"])
    val empty = taskUpdates(later, after(7))!!
    assertEquals(emptyList<JsonPrimitive>(), empty.ids())
    assertEquals(JsonPrimitive(id(7)), empty["nextAfter"])
  }

  @Test
  fun aRewindDiscardsTheCursorAndTheHiddenReport() {
    val second = notice(2)
    val items = listOf(notice(1), second, TranscriptItem.Cut("cut", second.key, 101), notice(3))
    assertNull(taskUpdates(items, after(2)))
    assertEquals(listOf(JsonPrimitive(id(3))), taskUpdates(items, after(1))!!.ids())
    assertEquals(JsonNull, taskUpdates(emptyList(), start)!!["nextAfter"])
  }

  @Test
  fun ignoreTextAndMismatchedMetadata() {
    val fake = notice(1)
    val text = fake.taskReport.toString()
    val items = listOf(
      TranscriptItem.FromThread("received", "worker-1", "Worker", "Codex", text),
      TranscriptItem.AgentMessage("said", text),
      TranscriptItem.Notice("notice", text, false),
      fake.copy(link = "worker-2"),
      fake.copy(key = "unrelated"),
      notice(2),
    )
    assertEquals(listOf(JsonPrimitive(id(2))), taskUpdates(items, start)!!.ids())
    assertNull(taskUpdates(items, after(1)))
  }

  @Test
  fun rejectUnknownFieldsAndInvalidCursors() {
    val items = listOf(notice(1))
    assertNull(taskUpdates(items, after(2)))
    for (bad in listOf(JsonNull, JsonPrimitive(1), JsonPrimitive(true), JsonPrimitive(""), JsonPrimitive("1-2-3-4-5"), start)) {
      assertNull(taskUpdates(items, buildJsonObject { put("after", bad) }))
    }
    assertNull(taskUpdates(items, buildJsonObject { put("after", id(1)); put("senderId", "other") }))
  }
}
