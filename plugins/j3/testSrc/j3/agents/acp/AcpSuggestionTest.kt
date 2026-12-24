package j3.agents.acp

import j3.agents.AgentEvent
import j3.agents.agentTest
import j3.agents.processForPrompt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** What an agent proposes as the next message, by the draft of the protocol, over a real pipe (#91). */
class AcpSuggestionTest {
  @TempDir lateinit var folder: Path

  private fun text(words: String) = """{"type":"text","text":"$words"}"""
  private fun suggests(vararg prompts: String) = "update '{\"sessionUpdate\":\"prompt_suggestions_update\",\"suggestions\":[${prompts.joinToString(",") { "{\"prompt\":[$it]}" }}]}'"
  private val said = """update '{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"Done."}}'"""
  private val end = """result '{"stopReason":"end_turn"}'"""

  private class Heard(val events: List<AgentEvent>, val lists: List<List<String>>, val ownTurns: Int)

  /** Sends one message to an agent that runs [script], and says what came: in the turn, as suggestions, and as turns of the agent's own. */
  private suspend fun heard(scope: CoroutineScope, script: String, asks: Boolean = true): Heard {
    val connection = processForPrompt(scope, "$script\necho > '${folder.resolve("over")}'\nread -r line")
    Files.deleteIfExists(folder.resolve("over"))
    if (asks) connection.askForSuggestions()
    val lists = CopyOnWriteArrayList<List<String>>()
    val own = CopyOnWriteArrayList<Unit>()
    try {
      connection.start(folder)
      scope.launch { connection.suggestionUpdates.collect { lists += it.texts } }
      scope.launch { connection.ownTurnSignals.collect { own += it } }
      val events = connection.prompt("go").toList()
      while (!Files.exists(folder.resolve("over"))) delay(5)
      delay(100)
      return Heard(events, lists.toList(), own.size)
    }
    finally {
      connection.close()
    }
  }

  private val turn = listOf(AgentEvent.MessageChunk("Done."), AgentEvent.TurnEnded("end_turn"))

  @Test
  fun `after the reply it is read at once, and it is no turn and no event`() = agentTest { scope ->
    val heard = heard(scope, listOf(said, end, "sleep 0.2", suggests(text("Run the tests"), text("Commit it"))).joinToString("\n"))
    assertEquals(turn, heard.events)
    assertEquals(listOf(listOf("Run the tests", "Commit it")), heard.lists)
    assertEquals(0, heard.ownTurns)
  }

  @Test
  fun `during the turn it counts at the end, when nothing of the agent came after it`() = agentTest { scope ->
    assertEquals(listOf(listOf("Run the tests")), heard(scope, listOf(said, suggests(text("Run the tests")), end).joinToString("\n")).lists)
    val step = """update '{"sessionUpdate":"tool_call","toolCallId":"c1","title":"Read","status":"completed"}'"""
    for (after in listOf(said, step)) assertEquals(emptyList<List<String>>(), heard(scope, listOf(suggests(text("Run the tests")), after, end).joinToString("\n")).lists)
    // What is no work of the agent takes nothing back.
    val commands = """update '{"sessionUpdate":"available_commands_update","availableCommands":[]}'"""
    assertEquals(listOf(listOf("Run the tests")), heard(scope, listOf(said, suggests(text("Run the tests")), commands, end).joinToString("\n")).lists)
  }

  @Test
  fun `an empty list withdraws, and an entry with a picture is skipped as a whole`() = agentTest { scope ->
    val picture = """{"type":"image","data":"AQID","mimeType":"image/png"}"""
    val heard = heard(scope, listOf(said, end, suggests("${text("Look")},$picture", picture, text("Run the tests")), "sleep 0.2", suggests()).joinToString("\n"))
    assertEquals(listOf(listOf("Run the tests"), emptyList()), heard.lists)
  }

  @Test
  fun `another form of it, another session and an agent that was not asked change nothing`() = agentTest { scope ->
    val forms = listOf("""update '{"sessionUpdate":"prompt_suggestions_update"}'""", """update '{"sessionUpdate":"prompt_suggestions_update","suggestions":"Run"}'""",
                       """echo '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"other","update":{"sessionUpdate":"prompt_suggestions_update","suggestions":[{"prompt":[${text("Other")}]}]}}}'""")
    val heard = heard(scope, (listOf(said) + forms + end + forms).joinToString("\n"))
    assertEquals(turn, heard.events)
    assertEquals(emptyList<List<String>>() to 0, heard.lists to heard.ownTurns)
    val odd = heard(scope, listOf(said, end, """update '{"sessionUpdate":"prompt_suggestions_update","suggestions":[1,{"prompt":"x"},{"prompt":[]},{"prompt":[{"type":"text"}]},{"prompt":[${text("Run the tests")}]}]}'""").joinToString("\n"))
    assertEquals(listOf(listOf("Run the tests")), odd.lists)
    assertEquals(emptyList<List<String>>(), heard(scope, listOf(said, end, suggests(text("Run the tests"))).joinToString("\n"), asks = false).lists)
  }

  @Test
  fun `the greeting asks for them only when it is told to, and keeps what it says else`() = agentTest { scope ->
    val got = folder.resolve("greeting.txt")
    for (asks in listOf(true, false)) {
      val program = """
        read -r line
        printf '%s' "${'$'}line" > '$got'
        id=${'$'}(printf '%s' "${'$'}line" | sed -n 's/.*"id":\([0-9]*\).*/\1/p')
        echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"protocolVersion":1,"agentCapabilities":{}}}'
        read -r line
        id=${'$'}(printf '%s' "${'$'}line" | sed -n 's/.*"id":\([0-9]*\).*/\1/p')
        echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"sessionId":"s1"}}'
        read -r line
      """.trimIndent()
      val connection = ProcessAgentConnection(scope, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> listOf("/bin/sh", "-c", program) }
      if (asks) connection.askForSuggestions()
      try {
        connection.start(folder)
        val greeting = Files.readString(got)
        assertEquals(asks, "\"session\":{\"promptSuggestions\":{}}" in greeting, greeting)
        assertTrue("\"elicitation\":" in greeting, greeting)
        assertFalse("prompt_suggestions" in greeting)
      }
      finally {
        connection.close()
      }
    }
  }

  @Test
  fun `Codex on 41b9fcb04dd2 - a list is of the reply before it, also when it is read after the next message went`() = agentTest { scope ->
    val connection = processForPrompt(scope, listOf(said, end, suggests(text("Run the tests")), "request", end, "read -r line").joinToString("\n"))
    connection.askForSuggestions()
    try {
      connection.start(folder)
      connection.prompt("one").toList()
      val got = kotlinx.coroutines.CompletableDeferred<j3.agents.Proposal>()
      scope.launch { connection.suggestionUpdates.collect { got.complete(it) } }
      val proposal = got.await()
      assertTrue(proposal.current())
      connection.prompt("two").toList()
      assertFalse(proposal.current())
    }
    finally { connection.close() }
  }

  @Test
  fun `Codex on 41b9fcb04dd2 - a no of the user while the agent starts keeps the capability out of the greeting`() = agentTest { scope ->
    val connection = processForPrompt(scope, listOf(end, "read -r line").joinToString("\n"))
    var on = true
    connection.askForSuggestions { on }
    on = false
    try {
      connection.start(folder)
      assertFalse(connection.asksSuggestions)
    }
    finally { connection.close() }
  }
}
