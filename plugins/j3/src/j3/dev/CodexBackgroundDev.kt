package j3.dev

import j3.J3Paths
import j3.agents.AgentConnection
import j3.agents.AgentDefinitions
import j3.agents.AgentEvent
import j3.agents.ToolStatus
import j3.agents.acp.ProcessWire
import j3.agents.acp.exitCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit

private const val PROMPT = """In this folder only: start a subagent that runs "sleep 60" and then answers "done". """ +
                           """Also start the shell command "sleep 30; echo done" so that it keeps running after your answer. """ +
                           """Do not wait for either. Then answer "started"."""
private const val LONG_COMMAND = "sleep 30; echo done"
private const val SHORT_COMMAND = "sleep 60"
private const val REFUSED = "refused, need a fresh dev folder and no previous record"
private val versions = Regex("""[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,6}""")
private val statuses = setOf("pending", "in_progress", "completed", "failed")
private val stateWords = setOf("pendingInit", "running", "completed", "interrupted", "errored", "shutdown", "notFound")
private val titles = setOf("spawnAgent", "wait", "sendInput", "resumeAgent", "closeAgent")
private val activities = setOf("Start subagent", "Interact with subagent", "Interrupt subagent", "Complete subagent")
private val kindWords = setOf("execute", "other", "read", "edit", "search", "think", "fetch", "delete", "move", "switch_mode")
private val inputs = setOf(
  "prompt", "senderThreadId", "receiverThreadIds", "agentsStates", "model", "reasoningEffort", "status",
  "agentThreadId", "agentPath", "activityKind", "command", "cwd", "parentToolCallId",
)

private fun JsonElement?.word() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject?.word(key: String) = this?.get(key).word()
private fun version(value: String?) = value?.takeIf(versions::matches) ?: "unknown"
private fun titleOf(value: String?) = value?.takeIf { it in titles }
  ?: activities.firstOrNull { value == it || value?.startsWith("$it ") == true } ?: "other"

/** Keep only fixed words, facts about fields and local numbers. Never save the text of an agent. */
internal class CodexProbeRecord(private val cwd: Path, private val write: (String) -> Unit = {}) {
  private val start = System.nanoTime()
  private val calls = mutableMapOf<String, String>()
  private val children = mutableMapOf<String, String>()
  private data class Request(val command: String?, val options: Map<String, String>)
  private val requests = mutableMapOf<String, Request>()
  private val adapter = mutableMapOf<String, String>()
  private val mapped = mutableMapOf<String, String>()
  private val commands = mutableSetOf<String>()
  private val shortCommands = mutableSetOf<String>()
  private var promptId: JsonElement? = null
  private var late = false
  private var outlived = "unknown"
  private var adapterVersion = "unknown"
  private var codexVersion = "unknown"
  private var background = false
  private var failed = false
  private var count = 0

  private fun call(id: String) = calls.getOrPut(id) { "call" + (calls.size + 1) }
  private fun child(id: String) = children.getOrPut(id) { "child" + (children.size + 1) }
  private fun note(text: String) {
    val millis = (System.nanoTime() - start) / 1_000_000
    write("$millis " + (if (late) "late " else "turn ") + text)
  }

  private fun parse(line: String): JsonObject? {
    if (++count > 10_000 || line.length > 1_000_000) {
      failed = true
      return null
    }
    val packet = try { Json.parseToJsonElement(line) as? JsonObject }
    catch (_: IllegalArgumentException) { null }
    if (packet == null) failed = true
    return packet
  }

  @Synchronized fun outbound(line: String) {
    val packet = parse(line) ?: return
    val method = packet.word("method")
    if (method == "session/prompt") promptId = packet["id"]
    if (method in setOf("initialize", "session/new", "session/prompt", "session/cancel")) note("sent $method")
  }

  @Synchronized fun inbound(line: String) {
    val packet = parse(line) ?: return
    val result = packet["result"] as? JsonObject
    val info = result?.get("agentInfo") as? JsonObject
    if (info != null) {
      adapterVersion = version(info.word("version"))
      codexVersion = version(info.word("codexVersion") ?: result.word("codexVersion"))
      note("adapter=$adapterVersion codex=$codexVersion")
    }
    if (promptId != null && packet["id"] == promptId && result.word("stopReason") == "end_turn") {
      note("end_turn $adapter")
      outlived = when {
        commands.isEmpty() -> "unknown"
        commands.any { adapter[it] == "in_progress" } -> "true"
        commands.all { adapter[it] in setOf("completed", "failed") } -> "false"
        else -> "unknown"
      }
      late = true
    }
    val params = packet["params"] as? JsonObject ?: return
    when (packet.word("method")) {
      "session/request_permission" -> rememberPermission(params)
      "session/update" -> tool(params["update"] as? JsonObject ?: return)
    }
  }

  private fun rememberPermission(params: JsonObject) {
    val tool = params["toolCall"] as? JsonObject ?: return
    val id = tool.word("toolCallId") ?: return
    val options = mutableMapOf<String, String>()
    for (item in (params["options"] as? JsonArray).orEmpty()) {
      val option = item as? JsonObject ?: continue
      val key = option.word("optionId") ?: continue
      options[key] = if (key in options) "duplicate" else option.word("kind").orEmpty()
    }
    val raw = tool["rawInput"] as? JsonObject
    val allowed = id !in requests && tool.word("kind") == "execute" && raw != null &&
                  raw.keys.all { it == "command" || it == "cwd" } && ("cwd" !in raw || raw.word("cwd") == cwd.toString())
    requests[id] = Request(if (allowed) raw.word("command") else null, options)
  }

  @Synchronized fun choice(event: AgentEvent.PermissionAsked): String? {
    val request = requests.remove(event.toolCallId) ?: return null
    val command = request.command
    val allow = !failed && event.toolKind == "execute" && event.paths.isEmpty() && command == event.command &&
                (command == SHORT_COMMAND || command == LONG_COMMAND)
    // The protocol repair can display an unknown choice as a rejection. Require the original kind as well.
    val kind = if (allow) "allow_once" else "reject_once"
    val answer = event.choices.firstOrNull { it.once && it.allows == allow && request.options[it.id] == kind } ?: return null
    return answer.id.takeIf { id -> event.choices.count { it.id == id } == 1 }
  }

  private fun tool(update: JsonObject) {
    val id = call(update.word("toolCallId") ?: return)
    val raw = update["rawInput"] as? JsonObject
    val title = titleOf(update.word("title"))
    val kind = update.word("kind")?.takeIf { it in kindWords } ?: "other"
    val status = update.word("status")?.takeIf { it in statuses }
    // Recognize a shell's argument list for the observation only. An approval still needs the exact command string.
    val args = raw?.get("command") as? JsonArray
    val command = if (args?.size == 3 && args[0].word()?.substringAfterLast('/') in setOf("sh", "bash", "zsh") &&
                      args[1].word() in setOf("-c", "-lc")) args[2].word() else raw.word("command")
    if (command == LONG_COMMAND) commands += id
    if (command == SHORT_COMMAND) shortCommands += id
    if (update.word("sessionUpdate") == "tool_call") adapter[id] = "pending"
    if (status != null) adapter[id] = status
    val output = update["rawOutput"] as? JsonObject
    val hasOutput = (update["content"] as? JsonArray)?.isNotEmpty() == true || output?.containsKey("output") == true
    note("adapter $id $title $kind " + (status ?: "unchanged") + " exit=" + (exitCode(output) != null) +
         " output=$hasOutput longCommand=" + (id in commands) + " shortCommand=" + (id in shortCommands))
    if (raw == null) return
    note("$id fields=" + raw.keys.intersect(inputs))
    for (field in listOf("senderThreadId", "agentThreadId")) raw.word(field)?.let { note("$id $field=" + child(it)) }
    raw.word("parentToolCallId")?.let { note("$id parent=" + call(it)) }
    for (receiver in (raw["receiverThreadIds"] as? JsonArray).orEmpty().take(32)) {
      receiver.word()?.let { note("$id receiver=" + child(it)) }
    }
    for ((key, state) in (raw["agentsStates"] as? JsonObject).orEmpty().entries.take(32)) {
      val value = state as? JsonObject
      val statusWord = (state.word() ?: value.word("status") ?: value.word("state"))?.takeIf { it in stateWords } ?: "unknown"
      note("$id " + child(key) + " $statusWord message=" + (value.word("message") != null))
    }
    raw.word("activityKind")?.takeIf { it in setOf("start", "interact", "interrupt", "complete") }?.let { note("$id activity=$it") }
  }

  private fun matches(command: String?) = " longCommand=" + (command == LONG_COMMAND) + " shortCommand=" + (command == SHORT_COMMAND)

  @Synchronized fun mapped(event: AgentEvent) {
    when (event) {
      is AgentEvent.ToolCallStarted -> {
        val id = call(event.id)
        mapped[id] = "pending"
        note("mapped $id " + titleOf(event.title) + " pending parent=" + (event.parent?.let(::call) ?: "none") + matches(event.command))
      }
      is AgentEvent.ToolCallUpdated -> {
        if (event.background != null) background = true
        val id = call(event.id)
        val status = when (event.status) {
          ToolStatus.PENDING -> "pending"
          ToolStatus.RUNNING -> "in_progress"
          ToolStatus.DONE -> "completed"
          ToolStatus.FAILED -> "failed"
          null -> null
        }
        if (status != null) mapped[id] = status
        note("mapped $id " + (status ?: "unchanged") + " exit=" + (event.exitCode != null) + " output=" + (event.output != null) +
             matches(event.command))
      }
      is AgentEvent.TurnEnded -> note("mapped end $mapped")
      is AgentEvent.Failed -> failed = true
      else -> Unit
    }
  }

  @Synchronized fun summary(): String {
    val facts = if (!late || failed) "outlived=unknown different=unknown"
                else "outlived=$outlived different=" + (adapter != mapped)
    return "adapter=$adapterVersion codex=$codexVersion $facts mappedBackground=$background"
  }
}

/** Start only the built-in connection. A probe has no tools, transcript or shared session. */
internal suspend fun codexBackgroundReal(): String =
  runCodexProbe(J3Paths.home(), Path.of(System.getProperty("user.home")), 120_000, AgentDefinitions.codex.connect)

private fun Path.key() = Files.readAttributes(this, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()

/** Reserve the private record before the first attempt. A failed start also uses the one attempt. */
internal suspend fun runCodexProbe(
  home: Path, user: Path, listenMs: Long, connect: (CoroutineScope) -> AgentConnection,
): String = withContext(Dispatchers.IO) {
  var started = false
  try {
    if (home != user.resolve(".j3-dev") || Files.isSymbolicLink(home) || devHomeProblem(home.toString(), user.toString()) != null) {
      return@withContext REFUSED
    }
    val base = home.toRealPath()
    if (base != user.toRealPath().resolve(home.fileName)) return@withContext REFUSED
    val scratch = base.resolve("scratch")
    val mode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
    if (Files.notExists(scratch, NOFOLLOW_LINKS)) Files.createDirectory(scratch, mode)
    if (!Files.isDirectory(scratch, NOFOLLOW_LINKS) || scratch.toRealPath() != scratch) return@withContext REFUSED
    val cwd = scratch.resolve("codex-background")
    if (!Files.notExists(cwd, NOFOLLOW_LINKS)) return@withContext REFUSED
    val record = base.resolve("codex-background-wire.txt")
    val privateFile = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
    Files.newByteChannel(record, setOf(CREATE_NEW, WRITE, NOFOLLOW_LINKS), privateFile).use { channel ->
      Files.createDirectory(cwd, mode)
      val key = checkNotNull(cwd.key())
      try {
        val writer = Channels.newWriter(channel, Charsets.UTF_8)
        val probe = CodexProbeRecord(cwd) {
          writer.write(it + "\n")
          writer.flush()
        }
        check(cwd.toRealPath() == cwd && cwd.key() == key)
        started = true
        val result = observeCodex(cwd, listenMs, probe, connect)
        writer.write("$result\n")
        writer.flush()
        result
      }
      finally {
        // Delete only the empty directory made above. Leave anything an agent put there in place.
        if (cwd.toRealPath() == cwd && cwd.key() == key) {
          try { Files.delete(cwd) }
          catch (_: java.nio.file.DirectoryNotEmptyException) { /* Keep the contents for review. */ }
        }
      }
    }
  }
  catch (e: CancellationException) { throw e }
  catch (_: Exception) { if (started) "outcome unknown, check the private record" else REFUSED }
}

private suspend fun observeCodex(
  cwd: Path, listenMs: Long, probe: CodexProbeRecord, connect: (CoroutineScope) -> AgentConnection,
): String = supervisorScope {
  val wire = ProcessWire(probe::inbound, probe::outbound)
  val agent = connect(CoroutineScope(currentCoroutineContext() + wire))
  suspend fun event(value: AgentEvent) {
    probe.mapped(value)
    when (value) {
      is AgentEvent.PermissionAsked -> agent.answerPermission(value.requestId, probe.choice(value))
      is AgentEvent.QuestionAsked -> agent.answerQuestion(value.requestId, null)
      else -> Unit
    }
  }
  var ended = false
  val complete = try {
    withTimeoutOrNull(300_000) {
      agent.start(cwd)
      val own = launch { agent.ownTurnSignals.collect { agent.takeOwnTurn()?.events?.collect(::event) } }
      val steps = launch { agent.backgroundSteps.collect(::event) }
      try {
        var done = false
        agent.prompt(PROMPT).collect {
          event(it)
          if (it is AgentEvent.TurnEnded && it.reason == "end_turn") done = true
        }
        if (done) delay(listenMs)
        done && agent.exited?.isCompleted != true
      }
      finally {
        own.cancelAndJoin()
        steps.cancelAndJoin()
      }
    } == true
  }
  catch (e: CancellationException) { throw e }
  catch (_: Exception) { false }
  finally {
    withContext(NonCancellable) {
      agent.close()
      ended = runCatching { agent.ended?.get(30, TimeUnit.SECONDS)?.allEnded == true }.getOrDefault(false)
    }
  }
  (if (complete) probe.summary() else "outcome unknown") + " ended=$ended"
}
