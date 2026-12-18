package j3.talk

import j3.threads.StartedBy
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TurnOutcome
import j3.withHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

@OptIn(ExperimentalPathApi::class)
class StartedThreadsTest {
  private val home = Files.createTempDirectory(Path.of("/tmp"), "j3t")
  private var messaging = Level.OFF
  private var starts = Level.ASK
  private var offs = 0L
  private var turn: Long? = 1L
  private var removed = emptySet<String>()
  private var onChild: () -> Unit = {}
  private var running = emptySet<String>()

  @AfterEach
  fun after() {
    home.deleteRecursively()
  }

  private fun run(block: (ThreadStore, TalkService, ThreadFacts, Long) -> Unit) = withHome(home.toString()) {
    val store = ThreadStore()
    val id = store.create("/p", "parent", null, "Parent").id
    val parent = store.update(id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 42L) }
    val talk = TalkService(store, home, agentName = { agent ->
      if (agent == "child") onChild()
      agent
    }, deliverer = { _, _, _, _, _ -> error("A status check cannot send a message") },
      starting = true, startLevels = { starts }, startLevelOffs = { offs }, levels = { messaging },
      isScratch = { false }, removedNow = { removed }, browserTurn = { turn }, canStop = { it in running })
    try {
      checkNotNull(talk.toolsFor(parent))
      block(store, talk, talk.facts(id)!!, talk.generationOf(id)!!)
    }
    finally {
      talk.close()
    }
  }

  private fun report(result: JsonObject): JsonObject {
    assertEquals(JsonPrimitive(false), result["isError"], result.toString())
    return Json.parseToJsonElement(result.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content).jsonObject
  }

  @Test
  fun `starting alone reveals only direct children in this project and no messages or working folder`() = run { store, talk, self, generation ->
    fun child(title: String, parent: String = self.id, project: String = self.project): String {
      val id = store.create(project, "child", null, title).id
      store.update(id) {
        it.copy(startedBy = StartedBy(parent, "Parent"), state = ThreadState.WORKING, branch = "secret",
                problem = "secret", lastSaid = "secret")
      }
      return id
    }
    val active = child("Active")
    val stale = child("Stale")
    val archived = child("Old")
    store.update(archived) { it.copy(state = ThreadState.SETTLED, outcome = TurnOutcome.LIMITED, archivedAt = 45L) }
    child("secret grandchild", active)
    child("secret other project", project = "/q")
    store.create("/p", "child", null, "secret unrelated")
    running = setOf(active, archived)
    val result = report(talk.listStarted(self, generation))
    assertFalse("secret" in result.toString())
    assertEquals(setOf("threads", "truncated", "read_thread", "send_message"), result.keys)
    for (key in listOf("truncated", "read_thread", "send_message")) assertEquals(JsonPrimitive(false), result[key])
    val rows = result.getValue("threads").jsonArray.associate { it.jsonObject.getValue("id").jsonPrimitive.content to it.jsonObject }
    assertEquals(setOf(active, stale, archived), rows.keys)
    val row = rows.getValue(active)
    assertEquals(setOf("id", "title", "state", "lastOutcome", "agent", "archived", "stoppable"), row.keys)
    assertEquals(JsonPrimitive("working"), row["state"])
    assertEquals(JsonNull, row["lastOutcome"])
    assertEquals(JsonPrimitive("child"), row["agent"])
    assertEquals(JsonPrimitive(true), row["stoppable"])
    assertEquals(JsonPrimitive(false), rows.getValue(stale)["stoppable"])
    assertEquals(JsonPrimitive(false), rows.getValue(archived)["stoppable"])
    assertEquals(JsonPrimitive(true), rows.getValue(archived)["archived"])
    assertEquals(JsonPrimitive("limited"), rows.getValue(archived)["lastOutcome"])
    messaging = Level.ASK
    val enabled = report(talk.listStarted(self, generation))
    for (key in listOf("read_thread", "send_message")) assertEquals(JsonPrimitive(true), enabled[key])
  }

  @Test
  fun `the cap counts only children and never splits a title character`() = run { store, talk, self, generation ->
    repeat(51) {
      val id = store.create("/p", "child", null, "x".repeat(119) + "😀").id
      store.update(id) { it.copy(startedBy = StartedBy(self.id, self.title)) }
    }
    val result = report(talk.listStarted(self, generation))
    assertEquals(JsonPrimitive(true), result["truncated"])
    val rows = result.getValue("threads").jsonArray.map { it.jsonObject }
    assertEquals(50, rows.size)
    assertEquals(store.list().filter { it.startedBy != null }.take(50).map { it.id }, rows.map { it.getValue("id").jsonPrimitive.content })
    assertTrue(rows.all { it.getValue("title").jsonPrimitive.content == "x".repeat(119) })
  }

  @Test
  fun `a stop, turn change, revoked permission, removal or replacement lease withholds the result`() = run { store, talk, self, generation ->
    val id = store.create("/p", "child", null, "Private").id
    store.update(id) { it.copy(startedBy = StartedBy(self.id, self.title)) }
    fun refused(change: () -> Unit) {
      onChild = change
      val result = talk.listStarted(self, generation)
      assertEquals(JsonPrimitive(true), result["isError"], result.toString())
      assertFalse("Private" in result.toString())
      onChild = {}
    }
    refused { talk.stopped(self.id) }
    refused { turn = 2L }
    refused { offs++ }
    refused { starts = Level.OFF }
    starts = Level.ASK
    refused { removed = setOf("/p") }
    removed = emptySet()
    refused { store.update(id) { it.copy(startedBy = null) } }
    assertTrue(report(talk.listStarted(self, generation)).getValue("threads").jsonArray.isEmpty())
    checkNotNull(talk.toolsFor(store.get(self.id)!!))
    refused {}
  }
}
