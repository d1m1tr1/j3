package j3.agents

import com.intellij.util.EnvironmentUtil
import j3.agents.acp.ProcessAgentConnection
import j3.agents.replay.ReplayAgent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** An agent j3 can start a thread with. [connect] makes a new, not yet started connection living in the given scope. */
class AgentDefinition(val id: String, val name: String, val connect: (CoroutineScope) -> AgentConnection)

object AgentDefinitions {
  /** Plays recorded turns. Costs nothing; used for trying the app out and for tests. */
  val replay = AgentDefinition("replay", "Replay") { ReplayAgent.connect(it) }

  /**
   * The ACP adapter for Claude Code, as listed in the ACP registry (entry `claude-acp`, read 2026-11-26).
   * Only the Apple-silicon macOS build is listed here because that is the only platform j3 is built for so far.
   * The adapter's licence is proprietary: j3 downloads it to the user's machine and never redistributes it.
   */
  val claudePackage = AgentPackage(
    id = "claude-acp",
    name = "Claude agent",
    version = "0.112.0",
    archiveUrl = "https://github.com/agentclientprotocol/claude-agent-acp/releases/download/v0.112.0/claude-agent-acp-darwin-arm64.zip",
    sha256 = "ada7afbea165c20e5ec50a190653309bfba528ed9f74ef86a24f2734329ec59c",
    command = "./claude-agent-acp",
  )

  /** Claude Code, using the sign-in the user already has. The adapter is downloaded the first time it is needed. */
  val claude = AgentDefinition("claude", "Claude Code") { scope ->
    // The login shell's environment, so the agent finds the same PATH and sign-in as a terminal would.
    // Claude's adapter starts in its "auto" mode, where it decides for itself what needs approval. j3's default is
    // to ask the user, so every session is switched to the adapter's ask-first mode ("default") straight away.
    ProcessAgentConnection(scope, EnvironmentUtil.getEnvironmentMap(), initialModeId = "default") {
      val installer = AgentInstaller()
      val command = installer.installed(claudePackage) ?: withContext(Dispatchers.IO) { installer.install(claudePackage) }
      listOf(command.toString())
    }
  }

  fun all(): List<AgentDefinition> = listOf(claude, replay)

  fun byId(id: String): AgentDefinition? = all().firstOrNull { it.id == id }
}
