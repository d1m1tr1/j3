package j3.sessions

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.browser.WebCommand
import j3.browser.WebReply
import j3.talk.Level
import j3.talk.TalkService
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withHome
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

@OptIn(ExperimentalPathApi::class)
class BrowserReplayTest {
  private val home = Files.createTempDirectory(Path.of("/tmp"), "j3b")

  @AfterEach
  fun after() = home.deleteRecursively()

  @Test
  fun `Replay reaches its own tabs via the bridge only while its prompt runs`() = withHome(home.toString()) {
    agentTest { scope ->
      val store = ThreadStore()
      val thread = store.create(Files.createDirectory(home.resolve("project")).toString(), "replay", null, "Browser")
      val tabId = "0eeeaabb-1243-4556-8abc-0123456789ab"
      val diagnostics = """{"failures":[{"path":"/shared.css","status":404}]}"""
      lateinit var session: ThreadSession
      val talk = TalkService(
        store, home, agentName = { "Replay" }, deliverer = { _, _, _, _, _ -> error("message") }, levels = { Level.OFF },
        browserEnabled = { true }, browserTurn = { session.browserTurn },
        browserCall = { id, operation, tab, command, valid, _ ->
          assertEquals(thread.id, id)
          assertTrue(valid())
          when (operation) {
            "list" -> {
              assertNull(tab)
              assertNull(command)
              WebReply(tabId)
            }
            "diagnostics" -> {
              assertEquals(tabId, tab)
              assertEquals(WebCommand.Diagnostics, command)
              WebReply(diagnostics)
            }
            else -> error("Unexpected operation $operation")
          }
        },
      )
      try {
        session = ThreadSession(thread.id, store, AgentDefinitions.replay, scope, talk = talk)
        assertNull(session.browserTurn)
        session.sentToAgent = { assertNull(session.browserTurn) }
        session.send("talk: browser_list {}")
        assertNull(session.browserTurn)
        val result = store.transcript(thread.id).filterIsInstance<TranscriptItem.ToolCall>().single()
        assertEquals(tabId, result.output)
        session.send("""talk: browser_diagnostics {"tab":"${result.output}"}""")
        assertNull(session.browserTurn)
        val calls = store.transcript(thread.id).filterIsInstance<TranscriptItem.ToolCall>()
        assertEquals(2, calls.size)
        assertEquals(diagnostics, calls.last().output)
      }
      finally {
        talk.close()
      }
    }
  }
}
