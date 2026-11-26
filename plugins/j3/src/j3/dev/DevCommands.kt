package j3.dev

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import j3.J3Paths
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSessions
import j3.threads.TranscriptItem
import j3.ui.chat.ThreadFiles
import j3.workspace.J3Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Files
import kotlin.io.path.exists
import kotlin.io.path.readText

private val LOG = logger<DevCommands>()

/**
 * Development builds only. Lets whoever is building j3 drive the running app without clicking: write a command to
 * `~/.j3/dev-command.txt` and the result appears in the log as a line starting with `j3 dev`.
 *
 * `smoke` creates a Replay thread, opens its tab, plays the showcase turn allowing its permission request, and reports
 * what ended up in the transcript. `claude-handshake` checks that Claude Code can be started, without sending a prompt.
 */
internal class DevCommands : ProjectActivity {
  override suspend fun execute(project: Project) {
    if (!ApplicationManager.getApplication().isInternal || !J3Workspace.isWorkspace(project)) return
    val file = J3Paths.home().resolve("dev-command.txt")
    while (true) {
      delay(500)
      if (!file.exists()) continue
      val command = file.readText().trim()
      Files.delete(file)
      try {
        when (command) {
          "smoke" -> smoke(project)
          "claude-handshake" -> claudeHandshake()
          else -> LOG.info("j3 dev: unknown command '$command'")
        }
      }
      catch (e: Exception) {
        LOG.warn("j3 dev $command: failed: ${e.message}", e)
      }
    }
  }

  /** Installs the Claude adapter if needed, starts it and opens a session, then closes it. Sends no prompt, so it costs nothing. */
  private suspend fun claudeHandshake() = coroutineScope {
    val folder = Files.createTempDirectory("j3-handshake")
    val scope = CoroutineScope(coroutineContext + SupervisorJob())
    val connection = AgentDefinitions.claude.connect(scope)
    try {
      val info = withTimeout(300_000) { connection.start(folder) }
      LOG.info("j3 dev claude handshake ok: ${info.models.size} models, current ${info.currentModelId}, models=${info.models.map { it.id }}")
    }
    catch (e: Exception) {
      LOG.info("j3 dev claude handshake failed: ${e.message}")
    }
    finally {
      connection.close()
      scope.cancel()
      Files.deleteIfExists(folder)
    }
  }

  private suspend fun smoke(project: Project) = coroutineScope {
    val sessions = ThreadSessions.getInstance()
    val thread = sessions.store.create(J3Paths.workspace().toString(), AgentDefinitions.replay.id, null, "New thread")
    withContext(Dispatchers.EDT) {
      FileEditorManager.getInstance(project).openFile(project.service<ThreadFiles>().file(thread.id), true)
    }
    val session = sessions.get(thread.id)
    val answering = launch {
      sessions.store.changes.collect {
        for (p in sessions.store.transcript(thread.id).filterIsInstance<TranscriptItem.Permission>()) {
          if (!p.resolved) session.answer(p.key, p.choices.first { it.allows }.id)
        }
      }
    }
    session.send("showcase")
    answering.cancel()
    val items = sessions.store.transcript(thread.id)
    val state = sessions.store.get(thread.id)?.state
    LOG.info("j3 dev smoke: items=${items.size} last=${items.lastOrNull()?.let { it::class.simpleName }} state=$state thread=${thread.id}")
  }
}
