package j3.agents

import com.intellij.util.EnvironmentUtil
import j3.agents.acp.ProcessAgentConnection
import j3.agents.replay.ReplayAgent
import j3.permissions.PermissionMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** An agent j3 can start a thread with. [connect] makes a new, not yet started connection living in the given scope. */
class AgentDefinition(
  val id: String,
  val name: String,
  /** The agent's own mode for each j3 permission mode it has an equivalent of. */
  val modeIds: Map<PermissionMode, String> = emptyMap(),
  val connect: (CoroutineScope) -> AgentConnection,
) {
  /** The permission modes a thread with this agent can use. "Auto" needs an automatic review of the agent's own. */
  val modes: List<PermissionMode>
    get() = PermissionMode.entries.filter { it != PermissionMode.AUTO || PermissionMode.AUTO in modeIds }
}

object AgentDefinitions {
  /** Plays recorded turns. Costs nothing; used for trying the app out and for tests. */
  val replay = AgentDefinition(
    "replay", "Replay",
    modeIds = mapOf(PermissionMode.SUPERVISED to "ask", PermissionMode.AUTO to "auto"),
  ) { ReplayAgent.connect(it) }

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
  val claude = AgentDefinition(
    "claude", "Claude Code",
    // Claude's adapter starts every session in "auto", where it decides for itself what needs approval. A thread's
    // permission mode is applied as soon as the session exists, so a supervised thread is switched to "default".
    modeIds = mapOf(
      PermissionMode.SUPERVISED to "default",
      PermissionMode.AUTO_ACCEPT_EDITS to "acceptEdits",
      PermissionMode.AUTO to "auto",
      PermissionMode.FULL_ACCESS to "bypassPermissions",
    ),
  ) { scope ->
    // The login shell's environment, so the agent finds the same PATH and sign-in as a terminal would.
    ProcessAgentConnection(scope, EnvironmentUtil.getEnvironmentMap()) { _, onStatus ->
      val installer = AgentInstaller()
      val command = installer.installed(claudePackage) ?: run {
        onStatus("Downloading the ${claudePackage.name} (about 130 MB). This happens once.")
        withContext(Dispatchers.IO) { installer.install(claudePackage) }
      }
      listOf(command.toString())
    }
  }

  fun all(): List<AgentDefinition> = listOf(claude, replay)

  fun byId(id: String): AgentDefinition? = all().firstOrNull { it.id == id }
}
