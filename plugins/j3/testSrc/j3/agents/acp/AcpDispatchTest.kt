package j3.agents.acp

import j3.agents.AgentEvent
import j3.agents.Attachment
import j3.agents.AttachmentKind
import j3.agents.Message
import j3.agents.agentTest
import j3.agents.processForPrompt
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** A connection asks whether a message may go right before the request goes on the wire. */
class AcpDispatchTest {
  @TempDir lateinit var folder: Path

  /** Reads one prompt, keeps it in a file, and answers. */
  private fun script(got: Path) = """
    printf '%s' "${'$'}line" > '$got'
    result '{"stopReason":"end_turn"}'
    read -r line
  """

  @Test
  fun `the claim comes after the attachments were read and right before the request`() = agentTest { scope ->
    val got = folder.resolve("got.txt")
    val shot = Files.write(folder.resolve("shot.png"), byteArrayOf(1, 2, 3))
    val connection = processForPrompt(scope, script(got))
    try {
      connection.start(folder)
      val message = Message("look", listOf(Attachment(shot.toString(), "shot.png", AttachmentKind.IMAGE, "image/png")))
      var claims = 0
      val events = connection.prompt(message) {
        claims++
        // The bytes were read: the file is not needed any more. And the agent has nothing yet.
        Files.delete(shot)
        assertFalse(Files.exists(got))
        true
      }.toList()
      assertEquals(listOf<AgentEvent>(AgentEvent.TurnEnded("end_turn")), events)
      assertEquals(1, claims)
      assertTrue("AQID" in Files.readString(got))
    }
    finally {
      connection.close()
    }
  }

  @Test
  fun `after a no nothing goes, the flow ends at once, and the next message goes as ever`() = agentTest { scope ->
    val got = folder.resolve("got.txt")
    val connection = processForPrompt(scope, script(got))
    try {
      connection.start(folder)
      assertEquals(emptyList<AgentEvent>(), withTimeout(1_000) { connection.prompt(Message("taken back")) { false }.toList() })
      assertFalse(Files.exists(got))
      assertEquals(listOf<AgentEvent>(AgentEvent.TurnEnded("end_turn")), connection.prompt(Message("sent")) { true }.toList())
      assertTrue("sent" in Files.readString(got) && "taken back" !in Files.readString(got))
    }
    finally {
      connection.close()
    }
  }

  @Test
  fun `an attachment that cannot be read asks for nothing`() = agentTest { scope ->
    val connection = processForPrompt(scope, script(folder.resolve("got.txt")))
    try {
      connection.start(folder)
      val events = connection.prompt(Message("look", listOf(Attachment(folder.resolve("none.png").toString(), "none.png", AttachmentKind.IMAGE, "image/png")))) { error("asked") }.toList()
      assertTrue((events.single() as AgentEvent.Failed).message.startsWith("Nothing was sent"))
    }
    finally {
      connection.close()
    }
  }
}
