package j3.agents

import j3.withTempHome
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** What a terminal starts so that a thread goes on in the agent's own program (#30). */
class OwnTerminalTest {
  private val id = "01a2b03a-bb27-7c01-8914-1757300e5296"

  @Test
  fun `each program opens the session by its id, and Codex goes without its background server`() {
    assertEquals(listOf("--resume", id), resumeWords("claude", id))
    assertEquals(listOf("resume", "--no-daemon", id), resumeWords("codex", id))
    for (other in listOf("gemini", "opencode", "antigravity", "replay", "custom:mine", "")) assertNull(resumeWords(other, id), other)
  }

  @Test
  fun `an id that has not the form of one is given to no program`() {
    for (bad in listOf("", " ", "--last", "-c", "$id ", " $id", "$id\n", "$id;ls", "\$(ls)", "01a2b03a", id.replace('a', 'g'), "../$id", "$id$id")) {
      assertNull(resumeWords("claude", bad), "'$bad'")
      assertNull(resumeWords("codex", bad), "'$bad'")
    }
  }

  @Test
  fun `the program of the threads is started, in the environment of the agents and nothing more`(): Unit = withTempHome { home ->
    val bin = home.resolve("bin")
    fakeCli(bin, "claude", "2.1.358 (Claude Code)")
    fakeCli(bin, "codex", "codex-cli 0.180.0")
    AgentPrograms.forTest = AgentProgramFinder({ mapOf("PATH" to "$bin") }, home = "$home")
    try {
      runBlocking {
        val env = mapOf("PATH" to "$bin", "HOME" to "$home", "TERM" to "dumb")
        for ((agent, words) in listOf("claude" to listOf("--resume", id), "codex" to listOf("resume", "--no-daemon", id))) {
          val terminal = ownTerminal(agent, id) { env }!!
          assertEquals(listOf(bin.toRealPath().resolve(agent).toString()) + words, listOf(java.nio.file.Path.of(terminal.argv.first()).toRealPath().toString()) + terminal.argv.drop(1))
          assertEquals(env + mapOf("TERM" to "xterm-256color", "COLORTERM" to "truecolor"), terminal.env)
        }
        assertNull(ownTerminal("claude", "--last") { error("Nothing is looked for.") })
        assertNull(ownTerminal("replay", id) { error("Nothing is looked for.") })
      }
      AgentPrograms.forTest = AgentProgramFinder({ mapOf("PATH" to "$home") }, home = "$home")
      assertThrows(ProgramProblem::class.java) { runBlocking { ownTerminal("claude", id) { emptyMap() } } }
    }
    finally {
      AgentPrograms.forTest = null
    }
  }
}
