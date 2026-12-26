package j3.agents

/** The agent's own program for a terminal (#30): the words of its process, and its whole environment. */
class OwnTerminal(val argv: List<String>, val env: Map<String, String>)

/** A session id as Claude Code and Codex make it. Anything else is given to no program. */
private val SESSION_ID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

/** Whether j3 knows how the program of [agentId] goes on with a session: the trial of 26 December 2026 was made with these two. */
internal fun goesOnInTerminal(agentId: String): Boolean = agentId == "claude" || agentId == "codex"

/**
 * What the program of [agentId] is told to go on with its session [sessionId]; null for an agent that j3 does not
 * know to do that, and for an id that has not the form of one. Codex goes without its background server, which could
 * keep the session when the program has ended.
 */
internal fun resumeWords(agentId: String, sessionId: String): List<String>? = when {
  !SESSION_ID.matches(sessionId) -> null
  agentId == "claude" -> listOf("--resume", sessionId)
  agentId == "codex" -> listOf("resume", "--no-daemon", sessionId)
  else -> null
}

/**
 * The installed program of [agentId], to go on with [sessionId] in a terminal: the program that j3's threads run
 * with, in the environment [env] of the agents and nothing more, so without j3's tools. Null as [resumeWords].
 * It fails with a [ProgramProblem] when the program is not there or too old.
 */
internal suspend fun ownTerminal(agentId: String, sessionId: String, env: () -> Map<String, String> = { AgentDefinitions.envFor(agentId) }): OwnTerminal? {
  val words = resumeWords(agentId, sessionId) ?: return null
  val program = AgentPrograms.ready(agentId).program.path
  // As j3's terminals say what they are.
  return OwnTerminal(listOf(program) + words, env() + mapOf("TERM" to "xterm-256color", "COLORTERM" to "truecolor"))
}
