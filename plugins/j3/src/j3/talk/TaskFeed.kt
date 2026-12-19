package j3.talk

import j3.threads.TranscriptItem
import j3.threads.visibleItems
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

private const val PAGE_SIZE = 5
internal val reportId = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
private val reportFields = setOf("id", "senderId", "turn", "at", "report")

/** Only a structured notice in the parent's transcript records a report. Chat text cannot create one. */
private fun TranscriptItem.Notice.record(): JsonObject? {
  val value = taskReport ?: return null
  val sender = link ?: return null
  if (value.keys != reportFields || value["senderId"] != JsonPrimitive(sender) || !LISTED_ID.matches(sender)) return null
  val id = (value["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
  if (!reportId.matches(id) || key != "talk-report-$id") return null
  val turn = value["turn"] as? JsonPrimitive ?: return null
  val at = value["at"] as? JsonPrimitive ?: return null
  if (turn.isString || at.isString || (turn.intOrNull ?: -1) < 0 || (at.longOrNull ?: -1L) < 0) return null
  val payload = value["report"] as? JsonObject ?: return null
  return value.takeIf { taskPayload(payload) == payload }
}

/** A cursor names the last report read. A rewind can remove it, so the caller must then restart the feed. */
internal fun taskUpdates(items: List<TranscriptItem>, args: JsonObject): JsonObject? {
  if (args.keys.any { it != "after" }) return null
  val after = args["after"] as? JsonPrimitive
  if ("after" in args && (after == null || !after.isString || !reportId.matches(after.content))) return null
  val reports = ArrayList<JsonObject>(PAGE_SIZE)
  var seeking = after != null
  var more = false
  for (item in visibleItems(items)) {
    if (item !is TranscriptItem.Notice || item.taskReport == null) continue
    if (seeking) {
      if (item.taskReport["id"] == after && item.record() != null) seeking = false
      continue
    }
    val record = item.record() ?: continue
    if (reports.size == PAGE_SIZE) {
      more = true
      break
    }
    reports.add(record)
  }
  if (seeking) return null
  return buildJsonObject {
    put("reports", JsonArray(reports))
    put("nextAfter", reports.lastOrNull()?.get("id") ?: after ?: JsonNull)
    put("hasMore", more)
    put("authority", "agent")
  }
}
