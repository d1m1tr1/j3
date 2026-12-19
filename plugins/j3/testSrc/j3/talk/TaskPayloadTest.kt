package j3.talk

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TaskPayloadTest {
  private val base = linkedMapOf(
    "summary" to JsonPrimitive("The new controls fit.\nThe tests passed."),
    "state" to JsonPrimitive("ready_for_review"),
    "requestId" to JsonPrimitive("follow-up_2"),
    "task" to JsonPrimitive("Review the thread list"),
  )

  @Test
  fun schemasDeclareTheSameFieldsAsTheParser() {
    val schemas = taskSchemas.associate { it.getValue("name").jsonPrimitive.content to it.getValue("inputSchema").jsonObject }
    assertEquals(setOf("report_task", "task_updates"), schemas.keys)
    for (schema in schemas.values) assertEquals(JsonPrimitive(false), schema["additionalProperties"])
    val report = schemas.getValue(TOOL_REPORT)
    assertEquals(base.keys, report.getValue("required").jsonArray.map { it.jsonPrimitive.content }.toSet())
    assertEquals(base.keys + listOf("paths", "tests", "questions", "commit"), report.getValue("properties").jsonObject.keys)
    val updates = schemas.getValue(TOOL_UPDATES)
    assertEquals(setOf("after"), updates.getValue("properties").jsonObject.keys)
    assertNull(updates["required"])
  }

  @Test
  fun retriesUseCanonicalOrderAndKeepEvidence() {
    val args = JsonObject(base + mapOf(
      "commit" to JsonPrimitive("deadcafe".repeat(5)),
      "questions" to JsonArray(listOf(JsonPrimitive("Which width?"))),
      "tests" to JsonArray(listOf(JsonPrimitive("12 passed"))),
      "paths" to JsonArray(listOf(JsonPrimitive("src/My file.kt"))),
    ))
    val result = checkNotNull(taskPayload(args))
    assertEquals(args, result)
    assertEquals(listOf("requestId", "task", "state", "summary", "paths", "tests", "questions", "commit"), result.keys.toList())
    assertEquals(result.toString(), taskPayload(JsonObject(args.toList().reversed().toMap())).toString())
    for (state in listOf("working", "blocked", "ready_for_review")) {
      assertNotNull(taskPayload(JsonObject(base + ("state" to JsonPrimitive(state)))))
    }
    assertNotNull(taskPayload(JsonObject(base + ("requestId" to JsonPrimitive("a".repeat(64))))))
  }

  @Test
  fun rejectMissingFieldsFalseAttributionAndMalformedValues() {
    for (name in base.keys) {
      assertNull(taskPayload(JsonObject(base - name)))
      for (invalid in listOf(JsonNull, JsonPrimitive(5), JsonPrimitive(false), JsonPrimitive("  "), JsonArray(emptyList()))) {
        assertNull(taskPayload(JsonObject(base + (name to invalid))))
      }
    }
    for (name in listOf("sender", "turn", "to", "approved", "id")) {
      assertNull(taskPayload(JsonObject(base + (name to JsonPrimitive("made-up")))))
    }
    for ((name, value) in listOf(
      "requestId" to "a".repeat(65), "requestId" to "é", "requestId" to "a.b", "state" to "done",
      "summary" to "a\u0000b", "summary" to "\uD800", "commit" to "main", "commit" to "123456g",
    )) assertNull(taskPayload(JsonObject(base + (name to JsonPrimitive(value)))))
    for (name in listOf("paths", "tests", "questions")) {
      for (invalid in listOf(JsonNull, JsonPrimitive("text"), JsonArray(listOf(JsonNull)), JsonArray(List(25) { JsonPrimitive("ok") }))) {
        assertNull(taskPayload(JsonObject(base + (name to invalid))))
      }
    }
  }

  @Test
  fun rejectCredentialsAndPathsOutsideTheCheckout() {
    for (path in listOf("/etc/hosts", "../other", "src/../other", "a//b", "~/file", "C:/project", "dir\\file", "a\nb")) {
      assertNull(taskPayload(JsonObject(base + ("paths" to JsonArray(listOf(JsonPrimitive(path)))))), path)
    }
    for (text in listOf("J3_TALK_SECRET=hidden", "API_TOKEN=hidden", "Bearer private", "https://one:two@example.org")) {
      assertNull(taskPayload(JsonObject(base + ("summary" to JsonPrimitive(text)))))
      assertNull(taskPayload(JsonObject(base + ("tests" to JsonArray(listOf(JsonPrimitive(text)))))))
    }
  }

  @Test
  fun theLimitCountsUtf8BytesAndJsonEscapes() {
    fun input(pad: String) = JsonObject(base + ("summary" to JsonPrimitive("界".repeat(1_960) + pad)))
    val left = 6_000 - input("").toString().toByteArray().size
    val exact = input(" ".repeat(left))
    assertEquals(6_000, exact.toString().toByteArray().size)
    assertNotNull(taskPayload(exact))
    assertNull(taskPayload(input(" ".repeat(left - 1) + "\n")))
  }
}
