package j3.talk

import j3.threads.TranscriptItem
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.text.MessageFormat
import java.util.ResourceBundle

private const val REPORT_LINE = "\ntask_updates · "
private val words by lazy { ResourceBundle.getBundle("messages.J3Chat") }

internal fun taskReceipt(id: String, duplicate: Boolean, notification: String? = null): JsonObject =
  toolResult(buildJsonObject {
    put("id", id)
    put("duplicate", duplicate)
    if (notification != null) put("notification", notification)
  }.toString(), false)

internal fun taskNotice(id: String, sender: ThreadFacts, turn: Int, at: Long, payload: JsonObject): TranscriptItem.Notice {
  val record = buildJsonObject {
    put("id", id)
    put("senderId", sender.id)
    put("turn", turn)
    put("at", at)
    put("report", payload)
  }
  val label = MessageFormat.format(words.getString("report.received"), shown(sender.title), turn.toString())
  return TranscriptItem.Notice("talk-report-$id", label, false, link = sender.id, taskReport = record)
}

internal fun taskMessage(id: String, payload: JsonObject): String = buildString {
  fun field(name: String) = payload.getValue(name).jsonPrimitive.content
  append(words.getString("report." + field("state"))).append(" · ").appendLine(field("task"))
  appendLine(field("summary"))
  for (name in listOf("paths", "tests", "questions")) {
    val list = payload[name]?.jsonArray ?: continue
    if (list.isEmpty()) continue
    appendLine(words.getString("report.$name"))
    for (item in list) append("• ").appendLine(item.jsonPrimitive.content)
  }
  if ("commit" in payload) append(words.getString("report.commit")).append(" · ").appendLine(field("commit"))
  append(words.getString("report.request")).append(" · ").append(field("requestId"))
  append(REPORT_LINE).append(id)
}

/** Only for display. The structured receipt in the transcript is the source of the report. */
internal fun deliveredReceipt(message: TranscriptItem.FromThread): Pair<String, String>? {
  if (message.note) return null
  val id = message.text.substringAfterLast(REPORT_LINE, "")
  if (!reportId.matches(id)) return null
  return message.fromThread to "talk-report-$id"
}
