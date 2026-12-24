package j3.agents

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** When j3 last looked for a new version of each agent (#90, Task 12). */
class AgentLooksTest {
  @Volatile private var clock = 1_800_000_000_000L
  private fun file(dir: Path) = dir.resolve("agent-versions.json")
  private fun looks(dir: Path, owned: () -> Unit = {}) = AgentLooks(file(dir), { clock }, owned)
  private fun onDisk(dir: Path) = Json.parseToJsonElement(Files.readString(file(dir))).jsonObject
  private fun names(dir: Path) = Files.list(dir).use { all -> all.map { it.fileName.toString() }.sorted().toList() }

  @Test
  fun `one reserve a day by agent, whatever the address`(@TempDir dir: Path) = agentTest {
    val looks = looks(dir)
    assertTrue(looks.reserve("claude", message = true))
    looks.answered("claude", "https://a.example/latest", "2.1.357")
    clock += LOOK_EVERY_MS - 1
    assertFalse(looks.reserve("claude", message = true))
    // Another install answers from another address: the day is of the agent.
    looks.answered("claude", "https://b.example/latest", "2.1.350")
    assertFalse(looks.reserve("claude", message = true))
    assertTrue(looks.reserve("codex", message = true), "each agent has a day of its own")
    clock += 1
    assertTrue(looks.reserve("claude", message = true))
  }

  @Test
  fun `two at once - one gets it`(@TempDir dir: Path) = agentTest { scope ->
    val looks = looks(dir)
    assertEquals(1, List(20) { scope.async { looks.reserve("claude", message = true) } }.awaitAll().count { it })
  }

  @Test
  fun `a failed look counts`(@TempDir dir: Path) = agentTest {
    val looks = looks(dir)
    looks.reserve("claude", message = true)
    looks.answered("claude", "https://a.example/latest", null)
    assertFalse(looks.reserve("claude", message = true))
    assertEquals(AgentLook(clock, "https://a.example/latest"), looks.all.value["claude"])
  }

  @Test
  fun `an answer without a version leaves what the same address said, and no other`(@TempDir dir: Path) {
    val looks = looks(dir)
    looks.answered("claude", "https://a.example/latest", "2.1.357")
    looks.answered("claude", "https://a.example/latest", null)
    assertEquals("2.1.357", looks.all.value["claude"]?.newest)
    looks.answered("claude", "https://b.example/latest", null)
    assertNull(looks.all.value["claude"]?.newest)
  }

  @Test
  fun `of two hidden versions the higher one stays, whichever is written last`(@TempDir dir: Path) {
    val looks = looks(dir)
    looks.hide("claude", "2.1.360")
    looks.hide("claude", "2.1.357")
    assertEquals("2.1.360", looks(dir).all.value["claude"]?.hidden)
    looks.hide("claude", "2.1.361")
    assertEquals("2.1.361", looks(dir).all.value["claude"]?.hidden)
  }

  @Test
  fun `Settings always may, and moves the day`(@TempDir dir: Path) = agentTest {
    val looks = looks(dir)
    assertTrue(looks.reserve("claude", message = true))
    clock += LOOK_EVERY_MS - 1
    assertTrue(looks.reserve("claude", message = false))
    clock += 2
    assertFalse(looks.reserve("claude", message = true))
  }

  @Test
  fun `it is on the disk before reserve returns, and after a new start of j3 the day holds`(@TempDir dir: Path) = agentTest {
    assertTrue(looks(dir).reserve("claude", message = true))
    assertEquals(clock, onDisk(dir).getValue("agents").jsonObject.getValue("claude").jsonObject.getValue("askedAt").jsonPrimitive.long)
    assertEquals(listOf("agent-versions.json"), names(dir))
    clock += LOOK_EVERY_MS - 1
    val next = looks(dir)
    assertFalse(next.reserve("claude", message = true))
    clock += 1
    assertTrue(next.reserve("claude", message = true))
  }

  @Test
  fun `not writable - a message may not, and Settings may`(@TempDir dir: Path) = agentTest {
    var other = true
    val looks = looks(dir) { if (other) error("another j3 has the home") }
    assertFalse(looks.reserve("claude", message = true))
    assertNull(looks.all.value["claude"], "nothing was asked, so no day began")
    assertTrue(looks.reserve("codex", message = false))
    assertTrue(names(dir).isEmpty())
    other = false
    assertTrue(looks.reserve("claude", message = true))
    // What could not be written before is there now too.
    assertEquals(setOf("claude", "codex"), onDisk(dir).getValue("agents").jsonObject.keys)
  }

  @Test
  fun `off and on again gives no second look, and what was hidden stays`(@TempDir dir: Path) = agentTest {
    val looks = looks(dir)
    looks.reserve("claude", message = true)
    looks.answered("claude", "https://a.example/latest", "2.1.357")
    looks.hide("claude", "2.1.357")
    looks.forgetAnswers()
    for (each in listOf(looks, looks(dir))) {
      assertEquals(AgentLook(clock, hidden = "2.1.357"), each.all.value["claude"])
      assertFalse(each.reserve("claude", message = true))
    }
    assertFalse("a.example" in Files.readString(file(dir)))
  }

  @Test
  fun `a time in the future becomes now, once`(@TempDir dir: Path) = agentTest {
    Files.writeString(file(dir), """{"version":1,"agents":{"claude":{"askedAt":${clock + 90 * LOOK_EVERY_MS}}}}""")
    assertFalse(looks(dir).reserve("claude", message = true))
    val then = clock
    clock += LOOK_EVERY_MS - 1
    val next = looks(dir)
    assertEquals(then, next.all.value["claude"]?.askedAt)
    assertFalse(next.reserve("claude", message = true))
    clock += 1
    assertTrue(next.reserve("claude", message = true))
  }

  @Test
  fun `a broken file counts as empty and is kept aside`(@TempDir dir: Path) = agentTest {
    for (text in listOf("{\"version\":1,\"agents\":{\"cl", "[]", "", """{"version":1,"agents":[]}""", """{"agents":{}}""")) {
      Files.writeString(file(dir), text)
      val looks = looks(dir)
      assertEquals(emptyMap<String, AgentLook>(), looks.all.value, text)
      // Reading changes nothing on the disk.
      assertEquals(text, Files.readString(file(dir)))
      assertTrue(looks.reserve("claude", message = true), text)
      assertEquals(text, Files.readString(dir.resolve("agent-versions.json.broken")))
      assertEquals(clock, looks(dir).all.value["claude"]?.askedAt)
    }
  }

  @Test
  fun `a file of a newer j3 is read and not written over`(@TempDir dir: Path) = agentTest {
    // One that is too long to be read is left alone too: nobody knows what is in it.
    val long = """{"version":2,"agents":{},"more":"${"x".repeat(1 shl 20)}"}"""
    Files.writeString(file(dir), long)
    assertFalse(looks(dir).reserve("claude", message = true))
    assertEquals(long, Files.readString(file(dir)))
    val text = """{"version":2,"agents":{"claude":{"askedAt":${clock - 5},"hidden":"2.1.357"}},"more":true}"""
    Files.writeString(file(dir), text)
    val looks = looks(dir)
    assertEquals(AgentLook(clock - 5, hidden = "2.1.357"), looks.all.value["claude"])
    clock += 2 * LOOK_EVERY_MS
    assertFalse(looks.reserve("claude", message = true), "the day could not be kept")
    assertTrue(looks.reserve("claude", message = false))
    looks.hide("claude", "2.1.360")
    assertEquals("2.1.360", looks.all.value["claude"]?.hidden)
    assertEquals(text, Files.readString(file(dir)))
    assertEquals(listOf("agent-versions.json"), names(dir))
  }

  @Test
  fun `what this j3 does not know is kept`(@TempDir dir: Path) {
    Files.writeString(file(dir), """{"version":1,"later":[1],"agents":{"claude":{"askedAt":5,"mood":"good"},"other":{"x":1},"odd":7}}""")
    looks(dir).hide("claude", "2.1.357")
    assertEquals(Json.parseToJsonElement("""{"version":1,"later":[1],"agents":{"claude":{"mood":"good","askedAt":5,"hidden":"2.1.357"},"other":{"x":1},"odd":7}}"""), onDisk(dir))
  }

  @Test
  fun `a file that cannot be read now is left alone`(@TempDir dir: Path) = agentTest {
    Files.createDirectories(file(dir).resolve("inside"))
    val looks = looks(dir)
    assertFalse(looks.reserve("claude", message = true))
    assertTrue(Files.isDirectory(file(dir).resolve("inside")))
    assertEquals(listOf("agent-versions.json"), names(dir))
  }
}
