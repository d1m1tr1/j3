package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import j3.J3Paths
import j3.agents.AgentConnection
import j3.agents.AgentDefinitions
import j3.agents.acp.AcpWireTap
import j3.sessions.ThreadSessions
import j3.threads.TranscriptItem
import j3.ui.chat.ThreadFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/** How long the wire is read after the start: what an agent sends later than this is not seen. */
private const val LISTEN_MS = 45_000L

/**
 * Part 46, steps 1 and 2: what the picker of a new thread lists before the start, what runs after a pick, and what
 * each real agent sends after `session/new`. For each agent: a new thread of the one fixed folder [repository] (in the
 * dev home), its picker, a pick as a click makes it (awaited, and read back from the thread), the start as the first
 * message would make it (a handshake and `session/new`, no prompt), every line the agent writes for [LISTEN_MS] after
 * the start, and the picker again. The session is closed in a `finally`, and the line waits until the agent's
 * processes have ended. Then the places where the agent documents its history are compared with a look before the
 * start ([historyPlaces]); a place that cannot be read fails the check. The wire goes to
 * `model-start-wire-<agent>.txt` in the dev home: what the agent wrote whole, of j3's own lines only the method.
 * A last case changes a Claude thread to Codex before its first message. Nothing is sent.
 */
internal suspend fun modelAtStartDev(project: Project, repository: String, remember: (String) -> Unit): List<String> {
  val sessions = ThreadSessions.getInstance()
  val store = sessions.store
  val lines = ArrayList<String>()

  suspend fun open(agentId: String): String {
    val thread = store.create(repository, agentId, null, "New thread")
    remember(thread.id)
    withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(project.service<ThreadFiles>().file(thread.id), true) }
    delay(2500)
    return thread.id
  }

  suspend fun editor(id: String): j3.ui.chat.ThreadEditor? = withContext(Dispatchers.EDT) {
    FileEditorManager.getInstance(project).getEditors(project.service<ThreadFiles>().file(id)).filterIsInstance<j3.ui.chat.ThreadEditor>().firstOrNull()
  }

  suspend fun picker(id: String, reopen: Boolean = true): String {
    if (reopen) j3.ui.chat.ComposerRequests.openPicker(id)
    delay(2000)
    return j3.ui.chat.PickerSeen.at[id]?.let { "models=${it.models} kept='${it.kept ?: ""}' efforts=${it.efforts}" } ?: "no picker drawn"
  }

  fun kept(agentId: String): String = try {
    sessions.knownModels.of(agentId, null)?.let { "kept ${it.models.size} models ${it.models.map { m -> m.id }.take(6)}" } ?: "nothing kept"
  }
  catch (e: Exception) {
    "kept unread"
  }

  for (agentId in listOf("claude", "codex", "antigravity")) {
    if (AgentDefinitions.byId(agentId) == null) {
      lines += "$agentId: not an agent of this home"
      continue
    }
    val places = try {
      withContext(Dispatchers.IO) { historyPlaces(agentId, repository) }
    }
    catch (e: Exception) {
      lines += "$agentId: the places of its history cannot be read (${e.javaClass.simpleName}); not started"
      continue
    }
    val before = withContext(Dispatchers.IO) { lookAt(places, listOf(repository)) }
    val wire = java.util.concurrent.ConcurrentLinkedQueue<String>()
    val at = System.currentTimeMillis()
    AcpWireTap.inbound = { wire += "+${System.currentTimeMillis() - at}ms < $it" }
    AcpWireTap.outbound = { wire += "+${System.currentTimeMillis() - at}ms > ${methodOf(it)}" }
    val processesBefore = ProcessHandle.current().descendants().map { it.pid() }.toList().toSet()
    var connection: AgentConnection? = null
    val id = open(agentId)
    val session = sessions.get(id)
    var line = "$agentId:"
    var processesEnded = false
    try {
      val source = kept(agentId)
      val before1 = picker(id)
      val pick = sessions.knownModels.of(agentId, null)?.models?.let { it.getOrNull(1) ?: it.firstOrNull() }?.id
      // The pick lands before the start: its job is awaited, and the thread is read back.
      val pickJob = pick?.let { editor(id)?.selectModelForDev(it) }
      val pickLanded = pickJob?.let { withTimeoutOrNull(10_000) { it.join(); true } } ?: false
      val stored = store.get(id)?.modelId
      // A pick that did not land, or landed as another model, does not show that a pick runs: the agent is not started.
      if (pick != null && (!pickLanded || stored != pick)) {
        pickJob?.cancel()
        throw IllegalStateException("the pick $pick did not land before the start (landed=$pickLanded stored=$stored)")
      }
      val startAt = System.currentTimeMillis()
      wire += "+${startAt - at}ms -- start"
      connection = withTimeoutOrNull(150_000) { session.startForDev() }
      val tookMs = System.currentTimeMillis() - startAt
      wire += "+${System.currentTimeMillis() - at}ms -- started=${connection != null}"
      val runsAtStart = store.get(id)?.modelId
      val listedAtStart = session.models.value.map { it.id }
      delay(if (connection != null) LISTEN_MS else 0)
      val listedLater = session.models.value.map { it.id }
      val efforts = session.efforts.value.map { it.id }
      val notices = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
      val after = picker(id)
      line += " source=[$source] pickerBefore=[$before1] pick=$pick pickLanded=$pickLanded storedBeforeStart=$stored started=${connection != null} in ${tookMs}ms" +
              " listedAtStart=$listedAtStart listedAfter${LISTEN_MS / 1000}s=$listedLater efforts=$efforts runs=$runsAtStart notices=$notices pickerAfter=[$after]"
    }
    catch (e: Exception) {
      line += " failed: ${e.javaClass.simpleName} ${e.message?.take(200)}"
    }
    finally {
      withContext(NonCancellable) {
        val ended = connection?.ended
        session.close()
        // The agent's processes have ended before its history is read: a process that still runs can still write.
        val endedOk = withContext(Dispatchers.IO) {
          val own = ended?.let { runCatching { it.get(30, TimeUnit.SECONDS).allEnded }.getOrDefault(false) } ?: true
          val deadline = System.currentTimeMillis() + 30_000
          var left = newProcesses(processesBefore)
          while (left.isNotEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(500)
            left = newProcesses(processesBefore)
          }
          own to left
        }
        AcpWireTap.inbound = null
        AcpWireTap.outbound = null
        processesEnded = endedOk.first && endedOk.second.isEmpty()
        line += " processesEnded=$processesEnded" + (if (endedOk.second.isEmpty()) "" else " stillRunning=${endedOk.second}")
      }
    }
    val sessionId = store.get(id)?.sessionId
    val file = J3Paths.home().resolve("model-start-wire-$agentId.txt")
    withContext(Dispatchers.IO) { Files.write(file, wire.toList()) }
    line += " sessionId=$sessionId wireLines=${wire.size} wire=$file history="
    // A process of the agent that still runs can still write: then the places are not looked at, and nothing is said.
    if (!processesEnded) {
      lines += line + "unknown (its processes still run)"
      continue
    }
    // Found again: a file that the session made (a new database of Codex) is looked at too.
    val placesAfter = try {
      (places + withContext(Dispatchers.IO) { historyPlaces(agentId, repository) }).distinct()
    }
    catch (e: Exception) {
      lines += line + "unknown (the places cannot be read after the session: ${e.javaClass.simpleName})"
      continue
    }
    val afterLook = withContext(Dispatchers.IO) { lookAt(placesAfter, listOfNotNull(repository, sessionId)) }
    val verdict = historyLeft(before, afterLook)
    line += (if (verdict.clean) "nothing left" else "left=${verdict.left} unread=${verdict.unread}") +
            " places=${placesAfter.size} filesBefore=${before.files.size} filesAfter=${afterLook.files.size} counts=${afterLook.counts.entries.joinToString { "${it.key.substringAfterLast('/')}=${it.value}" }}"
    lines += line
  }

  // A thread whose agent changes before its first message.
  val id = open("claude")
  val claude = picker(id)
  editor(id)?.setAgentForDev("codex")
  delay(1500)
  val atOnce = picker(id, reopen = false)
  val reopened = picker(id)
  lines += "change claude->codex: agent=${store.get(id)?.agentId} model=${store.get(id)?.modelId} before=[$claude] atOnce=[$atOnce] reopened=[$reopened] codexSource=[${kept("codex")}]"
  return lines
}

/** The processes under this app that were not there in [before] and still run, with their command. */
private fun newProcesses(before: Set<Long>): List<String> =
  ProcessHandle.current().descendants().filter { it.isAlive && it.pid() !in before }.map { "${it.pid()} ${it.info().command().orElse("?").substringAfterLast('/')}" }.toList()

/** The method of a line that j3 writes, or `result`/`error` for an answer; nothing else of it, since it can hold a secret. */
private fun methodOf(line: String): String =
  Regex("\"method\"\\s*:\\s*\"([^\"]{1,80})\"").find(line)?.groupValues?.get(1) ?: if (line.contains("\"error\"")) "error" else "result"

/**
 * The places where [agentId] documents that it keeps its sessions and its state, for the folder [cwd]:
 * - Claude Code (`CLAUDE_CONFIG_DIR`, else `~/.claude`): the transcripts of the folder in `projects/<the folder, each
 *   other sign as ->/`, at any depth; `history.jsonl` and `~/.claude.json` (the state of each folder), counted for the
 *   folder and the session; `todos`, `session-env`, `file-history`, `debug`, `shell-snapshots`, `sessions` and
 *   `plans`, for an entry named after the session.
 * A home that cannot be listed throws.
 * - Codex (`CODEX_HOME`, else `~/.codex`): `sessions/<today>` and `archived_sessions`, for a rollout named after the
 *   session; `history.jsonl`, `session_index.jsonl` and each `state_*.sqlite` and `thread_history_*.sqlite` with their
 *   `-wal`, counted for the folder and the session.
 * - Antigravity: `agy conversations list --limit 0` in the folder (its docs: "List saved conversations"; "Antigravity
 *   CLI scopes conversation histories directly to your current working directory"); and its app data folder
 *   `~/.gemini/antigravity-cli` (the docs name its `log/`): `conversations` and `brain` for an entry named after the
 *   session, `history.jsonl` and `conversation_summaries.db` counted.
 */
internal fun historyPlaces(agentId: String, cwd: String, home: Path = Path.of(System.getProperty("user.home")), env: Map<String, String> = System.getenv()): List<HistoryPlace> {
  return when (agentId) {
    "claude" -> {
      val config = env["CLAUDE_CONFIG_DIR"]?.let { Path.of(it) }
      val claude = config ?: home.resolve(".claude")
      listOf(HistoryPlace.Tree(claude.resolve("projects").resolve(cwd.replace(Regex("[^A-Za-z0-9]"), "-"))),
             HistoryPlace.Shared(claude.resolve("history.jsonl")),
             HistoryPlace.Shared(config?.resolve(".claude.json") ?: home.resolve(".claude.json"))) +
      listOf("todos", "session-env", "file-history", "debug", "shell-snapshots", "sessions", "plans").map { HistoryPlace.Named(claude.resolve(it)) }
    }
    "codex" -> {
      val codex = env["CODEX_HOME"]?.let { Path.of(it) } ?: home.resolve(".codex")
      val today = LocalDate.now()
      val day = codex.resolve("sessions").resolve("%04d".format(today.year)).resolve("%02d".format(today.monthValue)).resolve("%02d".format(today.dayOfMonth))
      // A home that cannot be listed throws: the check fails, and the databases are not taken as none.
      val databases = Files.list(codex).use { files ->
        files.map { it.fileName.toString() }.filter { Regex("(state|thread_history)_\\d+\\.sqlite(-wal)?").matches(it) }.sorted().toList()
      }
      listOf(HistoryPlace.Named(day), HistoryPlace.Named(codex.resolve("archived_sessions")),
             HistoryPlace.Shared(codex.resolve("history.jsonl")), HistoryPlace.Shared(codex.resolve("session_index.jsonl"))) +
      databases.map { HistoryPlace.Shared(codex.resolve(it)) }
    }
    "antigravity" -> {
      val data = home.resolve(".gemini").resolve("antigravity-cli")
      val agy = j3.agents.resolveCommand("agy", j3.agents.agentEnv()["PATH"]) ?: "agy"
      listOf(HistoryPlace.Command("agy conversations list", listOf(agy, "conversations", "list", "--limit", "0"), Path.of(cwd)),
             HistoryPlace.Named(data.resolve("conversations")), HistoryPlace.Named(data.resolve("brain")),
             HistoryPlace.Shared(data.resolve("history.jsonl")), HistoryPlace.Shared(data.resolve("conversation_summaries.db")))
    }
    else -> emptyList()
  }
}
