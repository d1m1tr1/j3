package j3.dev

import j3.J3Paths
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.acp.AcpWireTap
import j3.agents.acp.errorForLog
import j3.permissions.PermissionMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue

/** How long the agent's own word is waited for after each request: longer than the 3 s of a thread, so a late one is seen as late. */
private const val LOOK_MS = 6_000L

/** The mode that the agent says it is in, in a line of the wire: by a mode update, or by its option for the mode. Null in any other line. */
internal fun modeSaid(line: String): Pair<String, String>? {
  val whole = try { Json.parseToJsonElement(line) as? JsonObject } catch (_: Exception) { null } ?: return null
  if (text(whole["method"]) != "session/update") return null
  val update = (whole["params"] as? JsonObject)?.get("update") as? JsonObject ?: return null
  return when (text(update["sessionUpdate"])) {
    "current_mode_update" -> text(update["currentModeId"])?.let { "mode update" to it }
    "config_option_update" -> (update["configOptions"] as? JsonArray)?.filterIsInstance<JsonObject>()
      ?.firstOrNull { text(it["category"]) == "mode" || text(it["id"]) == "mode" }?.let { text(it["currentValue"]) }?.let { "option update" to it }
    else -> null
  }
}

private fun text(value: JsonElement?): String? = (value as? JsonPrimitive)?.takeIf { it.isString }?.content

/**
 * `review-modes` (#93, Task 0): whether an installed agent itself says that it is in the mode of a review. For Claude Code, Codex and
 * Antigravity: the greeting, a new session in an empty folder of the dev home, then Plan and the mode that asks first, each twice, and the
 * end. NO prompt is sent. A line for each agent: its modes, the one it starts in, and for each request whether it was accepted and after how
 * many ms the agent said the mode itself. The lines of the wire about modes go to `review-modes-<agent>.txt` in the dev home.
 */
internal suspend fun reviewModesDev(): List<String> {
  devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home"))?.let { return listOf("not run: $it") }
  return listOf("claude", "codex", "antigravity").map { id ->
    "$id: " + try { AgentDefinitions.byId(id)?.let { reviewModes(it) } ?: "not there" } catch (e: CancellationException) { throw e } catch (e: Exception) { "failed: ${errorForLog(e)}" }
  }
}

private suspend fun reviewModes(agent: AgentDefinition): String {
  val folder = withContext(Dispatchers.IO) { Files.createTempDirectory(Files.createDirectories(J3Paths.home()), "dev-review-modes") }
  val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
  val wire = ConcurrentLinkedQueue<String>()
  val said = ConcurrentLinkedQueue<Triple<Long, String, String>>()
  val sent = ConcurrentLinkedQueue<Pair<Long, String>>()
  AcpWireTap.inbound = { line ->
    val at = System.nanoTime()
    modeSaid(line)?.let { (how, mode) -> said += Triple(at, how, mode); wire += "< $how $mode" }
  }
  AcpWireTap.outbound = { line ->
    val method = Regex("\"method\"\\s*:\\s*\"([^\"]{1,80})\"").find(line)?.groupValues?.get(1)
    if (method != null) { sent += System.nanoTime() to method; wire += "> $method" }
  }
  val connection = agent.connect(scope)
  try {
    val info = withTimeout(120_000) { connection.start(folder) }
    val ids = agent.modeIds.ifEmpty { j3.agents.customModeIds(info.modeIds) }
    var line = "version=${info.programVersion} modes=${info.modeIds} starts=${info.currentModeId}"
    // Away and back, so that each request is a change. Codex has no Plan here: another mode of its own stands in for it, with nothing sent in it.
    val first = ids[PermissionMode.PLAN]?.takeIf { it in info.modeIds } ?: ids[PermissionMode.AUTO_ACCEPT_EDITS]
    for (id in listOf(first, ids[PermissionMode.SUPERVISED], first, ids[PermissionMode.SUPERVISED])) {
      if (id == null || id !in info.modeIds) { line += " | no such mode"; continue }
      val from = System.nanoTime()
      val accepted = withTimeout(30_000) { connection.selectMode(id) }
      val answered = (System.nanoTime() - from) / 1_000_000
      val until = System.nanoTime() + LOOK_MS * 1_000_000
      while (System.nanoTime() < until && said.none { it.first >= from && it.third == id }) delay(20)
      val word = said.firstOrNull { it.first >= from && it.third == id }
      val asked = sent.any { it.first >= from && it.second == "session/set_mode" }
      line += " | $id: asked=$asked accepted=$accepted after $answered ms, said by the agent=" +
              (word?.let { "${it.second} after ${(it.first - from) / 1_000_000} ms" } ?: "NO within $LOOK_MS ms")
    }
    return line + " | prompts sent=${sent.count { it.second == "session/prompt" }}"
  }
  finally {
    withContext(kotlinx.coroutines.NonCancellable) {
      try { connection.close() } catch (_: Exception) { }
      delay(500)
      AcpWireTap.inbound = null
      AcpWireTap.outbound = null
      scope.cancel()
      withContext(Dispatchers.IO) {
        Files.write(J3Paths.home().resolve("review-modes-${agent.id}.txt"), wire.toList())
        folder.toFile().deleteRecursively()
      }
    }
  }
}
