package j3.talk

import j3.browser.WebReply
import j3.permissions.PermissionMode
import j3.review.ReviewOf
import j3.threads.AgentIdentity
import j3.threads.ReviewMark
import j3.threads.ThreadStore
import j3.withTempHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/** A review reads and never acts through j3's own tools, whatever the settings of the project say (#93). */
class ReviewToolsTest {
  /** A store with a thread, a review of it and one of a pull request, and tools that are all on. What the tools did is in [did]. */
  private class Rig(home: java.nio.file.Path) {
    val store = ThreadStore()
    val did = CopyOnWriteArrayList<String>()
    val project = java.nio.file.Files.createDirectories(home.resolve("shop")).toString()
    val thread = store.create(project, "claude", null, "Totals")
    val review = store.create(project, "codex", null, "Review: Totals", review = ReviewMark(ReviewOf(thread.id, "Totals", ""), reviewer = AgentIdentity("codex")))
    val pull = store.create(project, "claude", null, "Review PR #45", permissionMode = PermissionMode.PLAN,
                            review = ReviewMark(ofPull = j3.pulls.PullReview(45, "o/n", "https://x/45", "Totals"), reviewer = AgentIdentity("claude")))
    val talk = TalkService(
      store, home, agentName = { it }, deliverer = { to, _, text, _, _ -> did += "send $to $text"; false }, levels = { Level.ALLOWED }, startLevels = { Level.ALLOWED },
      starting = true, starter = Starter { _, _, _, _ -> did += "start"; Started.Not("no") }, canStop = { did += "stop"; true }, isScratch = { false },
      browserEnabled = { true }, browserTurn = { 1L }, browserCall = { _, operation, _, _, _, _ -> did += "browser $operation"; WebReply("done") }, browserConfirm = { _, _, _ -> true },
    )
    private val gate = object : CallGate {
      override fun enter() = true
      override fun leave() {}
      override val generation = 1L
    }
    fun call(id: String, tool: String, args: String = "{}") = answerLine("""{"id":1,"method":"tools/call","params":{"name":"$tool","arguments":$args}}""", id, talk, gate)!!
    fun listed(id: String): Set<String> =
      Json.parseToJsonElement(answerLine("""{"id":1,"method":"tools/list"}""", id, talk, gate)!!).jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray.mapTo(HashSet()) { it.jsonObject["name"]!!.jsonPrimitive.content }
  }

  private fun rig(test: (Rig) -> Unit) = withTempHome { home ->
    val r = Rig(home)
    try { test(r) } finally { r.talk.close() }
  }

  private val arguments = mapOf(
    TOOL_SEND to { r: Rig -> """{"to":"${r.thread.id}","text":"fix it"}""" }, TOOL_START to { _: Rig -> """{"text":"fix it"}""" }, TOOL_STOP to { r: Rig -> """{"id":"${r.thread.id}"}""" },
    TOOL_UPDATE_NOTES to { _: Rig -> """{"section":"done","expected_revision":"x","text":"y"}""" }, TOOL_CLAIM to { _: Rig -> """{"files":["a.kt"]}""" },
  )

  @Test
  fun `every tool of j3 is on one of the two lists, and on one only`() {
    assertEquals(emptySet<String>(), TOOL_NAMES.toSet() - REVIEW_ALLOWED_TOOLS - REVIEW_REFUSED_TOOLS, "A new tool: may a review use it? Put it on a list in ReviewTools.kt.")
    assertEquals(emptySet<String>(), REVIEW_ALLOWED_TOOLS intersect REVIEW_REFUSED_TOOLS)
    assertEquals(emptySet<String>(), REVIEW_ALLOWED_TOOLS + REVIEW_REFUSED_TOOLS - TOOL_NAMES.toSet(), "a tool that is gone")
    // One that nobody put on a list is refused.
    assertEquals(REFUSED_IN_REVIEW, reviewRefusal(true, "a_new_tool"))
    assertEquals(null, reviewRefusal(false, "a_new_tool"))
  }

  @Test
  fun `with everything allowed in the project a review is offered no tool that acts, and a call of one does nothing`() = rig { r ->
    for (id in listOf(r.review.id, r.pull.id)) {
      assertEquals(emptySet<String>(), r.listed(id) intersect REVIEW_REFUSED_TOOLS)
      assertTrue(r.listed(id).containsAll(setOf(TOOL_LIST, TOOL_READ, "browser_read")), "${r.listed(id)}")
      for (tool in REVIEW_REFUSED_TOOLS) {
        val answer = r.call(id, tool, arguments[tool]?.invoke(r) ?: "{}")
        assertTrue(REFUSED_IN_REVIEW in answer, "$tool: $answer")
      }
    }
    assertEquals(emptyList<String>(), r.did.toList())
    assertEquals(3, r.store.list().size)
  }

  @Test
  fun `the act itself looks once more, for a call that was let in before`() = rig { r ->
    val review = r.talk.facts(r.review.id)!!
    val other = r.talk.facts(r.thread.id)!!
    assertEquals(REFUSED_IN_REVIEW, r.talk.send(review, other, "fix it", null))
    assertEquals(REFUSED_IN_REVIEW, r.talk.start(review, StartAsk("fix it", "Fix", null, null), null))
    assertEquals(REFUSED_IN_REVIEW, r.talk.stop(review, r.thread.id, null))
    assertTrue(REFUSED_IN_REVIEW in r.talk.work(review, TOOL_CLAIM, kotlinx.serialization.json.JsonObject(emptyMap()), 1L).toString())
    assertTrue(REFUSED_IN_REVIEW in r.talk.tasks(review, TOOL_REPORT, kotlinx.serialization.json.JsonObject(emptyMap()), 1L).toString())
    assertEquals(emptyList<String>(), r.did.toList())
  }

  @Test
  fun `a review reads, another thread may write to it, and a thread that is no review acts as before`() = rig { r ->
    assertTrue("Totals" in r.call(r.review.id, TOOL_LIST))
    assertTrue(REFUSED_IN_REVIEW !in r.call(r.review.id, "browser_list"))
    r.talk.send(r.talk.facts(r.thread.id)!!, r.talk.facts(r.review.id)!!, "look again", null)
    assertEquals(listOf("send ${r.review.id} look again"), r.did.toList())
    assertTrue(r.listed(r.thread.id).containsAll(setOf(TOOL_SEND, TOOL_START, TOOL_STOP, "browser_click")))
  }

  @Test
  fun `the overview names the second opinion where the tool is, and never in a review`() {
    assertTrue("Get a second opinion from this thread's reviewer." in toolInstructions(setOf(TOOL_ASK_REVIEWER), isReview = false))
    assertTrue("second opinion" !in toolInstructions(setOf(TOOL_SHOW_FILE), isReview = false))
    assertTrue("second opinion" !in toolInstructions(setOf(TOOL_REPORT_FINDINGS), isReview = true))
    assertTrue(toolInstructions(TOOL_NAMES.toSet(), isReview = false).length < INSTRUCTIONS_MAX, "nothing is cut")
  }
}
