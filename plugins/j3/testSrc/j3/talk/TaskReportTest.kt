package j3.talk

import j3.threads.StartedBy
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

@OptIn(ExperimentalPathApi::class)
class TaskReportTest {
  private val home = Files.createTempDirectory(Path.of("/tmp"), "j3t")
  private val level = AtomicReference(Level.ALLOWED)
  private val notifications = CopyOnWriteArrayList<Pair<String, String>>()

  @AfterEach
  fun after() {
    home.deleteRecursively()
  }

  private fun payload(request: String, summary: String = "Added coverage") = buildJsonObject {
    put("requestId", request)
    put("task", "Check the picker")
    put("state", "ready_for_review")
    put("summary", summary)
  }

  private fun success(reply: JsonObject): JsonObject {
    assertEquals(JsonPrimitive(false), reply["isError"], reply.toString())
    val text = reply.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content
    return Json.parseToJsonElement(text).jsonObject
  }

  private fun denied(reply: JsonObject) {
    assertEquals(JsonPrimitive(true), reply["isError"], reply.toString())
  }

  private inner class Session(val store: ThreadStore, val parent: String, val child: String) : AutoCloseable {
    val talk = TalkService(
      store, home, agentName = { it },
      deliverer = { to, from, _, _, note ->
        check(!note)
        notifications.add(to to from.id)
        true
      },
      levels = { level.get() }, isScratch = { false }, browserTurn = { 1L }, askLimitMs = 5_000L,
    )

    init {
      for (id in listOf(parent, child)) {
        val thread = store.update(id) { it.copy(state = ThreadState.WORKING, turnStartedAt = System.currentTimeMillis()) }
        checkNotNull(talk.toolsFor(thread))
      }
    }

    fun call(id: String, tool: String, args: JsonObject, generation: Long = talk.generationOf(id)!!) =
      talk.tasks(talk.facts(id)!!, tool, args, generation)

    fun report(request: String) = call(child, TOOL_REPORT, payload(request))

    fun updates(after: String? = null) = success(call(parent, TOOL_UPDATES, buildJsonObject {
      if (after != null) put("after", after)
    })).getValue("reports").jsonArray

    override fun close() = talk.close()
  }

  private fun runSession(block: Session.() -> Unit) = withHome(home.toString()) {
    val store = ThreadStore()
    val parent = store.create("/p", "parent", null, "Parent")
    val child = store.create("/p", "worker", null, "Worker")
    store.update(child.id) { it.copy(startedBy = StartedBy(parent.id, parent.title)) }
    store.appendFlushed(child.id, TranscriptItem.UserMessage("t1-u", "Check the picker"))
    Session(store, parent.id, child.id).use(block)
  }

  @Test
  fun aBusyParentCanRecoverReportsAfterRestartWithoutASecondNotification() = runSession {
    val first = success(report("picker"))
    val id = first.getValue("id").jsonPrimitive.content
    assertEquals(JsonPrimitive(false), first["duplicate"])
    val entry = updates().single().jsonObject
    assertEquals(JsonPrimitive(child), entry["senderId"])
    assertEquals(JsonPrimitive(1), entry["turn"])
    assertEquals(payload("picker"), entry["report"])
    assertEquals(JsonPrimitive(id), entry["id"])
    assertEquals(listOf(parent to child), notifications.toList())
    close()
    Session(ThreadStore(), parent, child).use { restarted ->
      assertEquals(entry, restarted.updates().single())
      val retry = success(restarted.report("picker"))
      assertEquals(first["id"], retry["id"])
      assertEquals(JsonPrimitive(true), retry["duplicate"])
      assertTrue(restarted.updates(id).isEmpty())
      assertEquals(1, notifications.size)
      restarted.store.append(child, TranscriptItem.UserMessage("t2-u", "Follow up"))
      val next = success(restarted.report("follow-up"))
      val update = restarted.updates(id).single().jsonObject
      assertEquals(next["id"], update["id"])
      assertEquals(JsonPrimitive(2), update["turn"])
      assertEquals(2, notifications.size)
    }
  }

  @Test
  fun retriesDoNotConsumeTheTurnBudgetAndCollisionsCannotReplaceReports() = runSession {
    val first = success(report("one"))
    assertEquals(first["id"], success(report("one"))["id"])
    denied(call(child, TOOL_REPORT, payload("one", "Different result")))
    success(report("two"))
    success(report("three"))
    denied(report("four"))
    val reports = updates()
    assertEquals(3, reports.size)
    assertEquals(payload("one"), reports.first().jsonObject["report"])
    assertEquals(3, notifications.size)
  }

  @Test
  fun onlyTheCurrentChildSessionCanReportToItsActualParent() = runSession {
    denied(call(parent, TOOL_REPORT, payload("root")))
    denied(call(child, TOOL_REPORT, JsonObject(payload("spoof") + ("senderId" to JsonPrimitive(parent)))))
    val generation = talk.generationOf(child)!!
    checkNotNull(talk.toolsFor(store.get(child)!!))
    denied(call(child, TOOL_REPORT, payload("stale"), generation))
    val other = store.create("/other", "parent", null, "Unrelated")
    store.update(child) { it.copy(startedBy = StartedBy(other.id, other.title)) }
    denied(report("wrong-project"))
    assertTrue(updates().isEmpty())
    assertTrue(notifications.isEmpty())
  }

  @Test
  fun approvalComesBeforePersistenceAndRevocationWithdrawsTheRequest() = runSession {
    level.set(Level.ASK)
    val cards = LinkedBlockingQueue<TranscriptItem.TalkAsk>()
    store.onItem = { id, _, item ->
      if (id == child && item is TranscriptItem.TalkAsk && item.state == "asked") cards.add(item)
    }
    fun answer(request: String, send: Boolean, revoke: Boolean = false): JsonObject {
      val pending = CompletableFuture.supplyAsync { report(request) }
      val card = checkNotNull(cards.poll(3, TimeUnit.SECONDS))
      assertEquals(parent, card.toThread)
      assertTrue(updates().isEmpty())
      assertTrue(notifications.isEmpty())
      if (revoke) {
        level.set(Level.OFF)
        talk.toolsChanged("/p")
      }
      talk.answerAsk(child, card.key, send)
      return pending.get(5, TimeUnit.SECONDS)
    }
    denied(answer("deny", send = false))
    denied(answer("revoke", send = true, revoke = true))
    denied(call(parent, TOOL_UPDATES, JsonObject(emptyMap())))
    level.set(Level.ASK)
    success(answer("allow", send = true))
    assertEquals(payload("allow"), updates().single().jsonObject["report"])
    assertEquals(listOf(parent to child), notifications.toList())
  }
}
