package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSessions
import j3.threads.TranscriptItem
import j3.ui.chat.ThreadFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate

/**
 * Part 46, step 1: what the picker of a new thread lists before the start, and what runs after a pick, for each real
 * agent ([agents]). For each: a new thread of [repository], its picker, a pick as a click makes it, the start as the
 * first message would make it (a handshake and `session/new`, no prompt), what runs, and the picker again. Then a
 * Claude thread whose agent is changed to Codex before its first message. Each agent is closed; nothing is sent.
 * Each line also says which files appeared in the folders where Claude and Codex keep their sessions.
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
    val agent: AgentDefinition? = AgentDefinitions.byId(agentId)
    if (agent == null) {
      lines += "$agentId: not an agent of this home"
      continue
    }
    val id = open(agentId)
    val source = kept(agentId)
    val before = picker(id)
    val pick = sessions.knownModels.of(agentId, null)?.models?.let { it.getOrNull(1) ?: it.firstOrNull() }?.id
    if (pick != null) editor(id)?.selectModelForDev(pick)
    delay(1000)
    val picked = store.get(id)?.modelId
    val history = withContext(Dispatchers.IO) { histories(repository) }
    val session = sessions.get(id)
    val at = System.currentTimeMillis()
    val started = withTimeoutOrNull(150_000) { session.startForDev() }
    val tookMs = System.currentTimeMillis() - at
    val runs = store.get(id)?.modelId
    val listed = session.models.value.map { it.id }
    val efforts = session.efforts.value.map { it.id }
    val notices = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
    val after = picker(id)
    session.close()
    delay(1500)
    val left = withContext(Dispatchers.IO) { histories(repository) } - history
    lines += "$agentId: source=[$source] pickerBefore=[$before] pick=$pick storedPick=$picked started=$started in ${tookMs}ms " +
             "listedAtStart=$listed effortsAtStart=$efforts runs=$runs notices=$notices pickerAfter=[$after] newHistoryFiles=$left"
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

/**
 * The files in the folders where Claude and Codex document that they keep their sessions, for [cwd]:
 * `~/.claude/projects/<cwd with each other sign as ->/` and `~/.codex/sessions/<yyyy>/<mm>/<dd>/`. Only these two folders are listed.
 */
private fun histories(cwd: String): Set<String> {
  val home = Path.of(System.getProperty("user.home"))
  val claude = (System.getenv("CLAUDE_CONFIG_DIR")?.let { Path.of(it) } ?: home.resolve(".claude")).resolve("projects").resolve(cwd.replace(Regex("[^A-Za-z0-9]"), "-"))
  val today = LocalDate.now()
  val codex = (System.getenv("CODEX_HOME")?.let { Path.of(it) } ?: home.resolve(".codex")).resolve("sessions")
    .resolve("%04d".format(today.year)).resolve("%02d".format(today.monthValue)).resolve("%02d".format(today.dayOfMonth))
  fun list(folder: Path, tag: String): List<String> = try {
    if (!Files.isDirectory(folder)) emptyList() else Files.list(folder).use { files -> files.map { "$tag/${it.fileName}" }.toList() }
  }
  catch (_: Exception) {
    emptyList()
  }
  return (list(claude, "claude") + list(codex, "codex")).toSet()
}
