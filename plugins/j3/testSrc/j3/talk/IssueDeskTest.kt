package j3.talk

import j3.permissions.PermissionMode
import j3.threads.DurableKind
import j3.threads.DurableState
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The cards of changes on GitHub and of a project's board, from the call of the agent to what it is told (#92), over a GitHub that is made up. */
class IssueDeskTest {
  /** What `gh` says, and what was sent through it. */
  private class GitHub {
    var public = true
    var updated = "2026-12-24T10:00:00Z"
    var title = "Checkout is slow"
    var body = "The checkout takes 4 s.\nWe do not know why."
    var column: String? = "In progress"
    val comments = ArrayList<String>()
    val writes = AtomicInteger()
    /** How a change ends: null as it should. */
    var fails: GhFailure? = null
    /** The change is made all the same. */
    var madeAnyway = false
    var scope = true
    var before: () -> Unit = {}
    var moved: String? = null

    fun run(args: List<String>, stdin: String?): Pair<GhCommandOutput?, GhFailure> {
      fun ok(json: String) = GhCommandOutput(0, json, "") to GhFailure.NONE
      val path = args.first { it.startsWith("repos/") || it == "user" || it == "graphql" }
      if (path == "graphql") {
        if (!scope) return GhCommandOutput(1, "", "your token has not been granted the required scopes") to GhFailure.NO_SCOPE
        val query = stdin.orEmpty()
        val board = """{"id":"B1","title":"Shop roadmap","closed":false,"viewerCanUpdate":true,"owner":{"login":"acme"},"items":{"totalCount":48},"fields":{"nodes":[{"name":"Status","options":[{"name":"In progress"},{"name":"Ready for test"}]}]}}"""
        return when {
          "updateProjectV2ItemFieldValue" in query -> { writes.incrementAndGet(); moved = "Ready for test"; column = moved; ok("""{"data":{"updateProjectV2ItemFieldValue":{"projectV2Item":{"id":"C1"}}}}""") }
          "repository(owner: \$owner, name: \$name) { projectsV2" in query -> ok("""{"data":{"repository":{"projectsV2":{"nodes":[$board]}}}}""")
          "projectItems" in query -> ok("""{"data":{"repository":{"issue":{"id":"I1","projectItems":{"pageInfo":{"hasNextPage":false},"nodes":[{"id":"C1","project":{"id":"B1"},"fieldValueByName":{"name":"$column"}}]}}},"node":{"fields":{"pageInfo":{"hasNextPage":false},"nodes":[{"id":"F1","name":"Status","options":[{"id":"o1","name":"In progress"},{"id":"o2","name":"Ready for test"}]}]}}}}""")
          else -> ok("""{"data":{}}""")
        }
      }
      if ("-X" in args) {
        before()
        writes.incrementAndGet()
        val said = Json.parseToJsonElement(stdin!!).jsonObject
        if (fails == null || madeAnyway) said["body"]?.let { if ("comments" in path) comments += it.jsonPrimitive.content else body = it.jsonPrimitive.content }
        fails?.let { return null to it }
        return ok("""{"number":${if (path.endsWith("/issues")) 214 else 92},"html_url":"https://github.com/acme/shop/issues/${if (path.endsWith("/issues")) 214 else 92}"}""")
      }
      return when {
        path == "user" -> ok("""{"id":5,"login":"someone"}""")
        path == "repos/acme/shop" -> ok("""{"id":9,"private":${!public}}""")
        "/comments" in path -> ok(comments.joinToString(",", "[", "]") { """{"user":{"id":5},"created_at":"${java.time.Instant.now()}","body":${JsonPrimitive(it)},"html_url":"https://github.com/acme/shop/issues/92#c"}""" })
        else -> ok("""{"number":92,"state":"open","title":"$title","body":${JsonPrimitive(body)},"updated_at":"$updated","html_url":"https://github.com/acme/shop/issues/92","labels":[]}""")
      }
    }
  }

  private inner class App(home: java.nio.file.Path) : AutoCloseable {
    val store = ThreadStore()
    val github = GitHub()
    var choice: ProjectBoardChoice? = null
    val told = ArrayList<String>()
    val id = store.create("/work/shop", "claude", null, "T", permissionMode = PermissionMode.SUPERVISED).id
    fun talk(store: ThreadStore = this.store, at: java.nio.file.Path) = TalkService(
      store = store, home = at, agentName = { "Claude" }, deliverer = { _, _, _, _, _ -> false }, levels = { Level.OFF }, browserTurn = { 1L }, waitRepo = { "acme/shop" },
      projectBoardChoice = { choice }, saveProjectBoard = { project, next -> choice = next; store.clearProjectIssueGrants(project) }, issuesEnabled = true, issueRunner = github::run, onDurableWaiting = { told += it },
    )
    val talk = talk(at = home)
    init {
      store.append(id, TranscriptItem.UserMessage("t1-u", "Look at the issue"))
      store.update(id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 1L) }
    }
    val tools = talk.toolsFor(store.get(id)!!)!!
    val desk get() = talk.issueDesk
    private var n = 0
    val version get() = issueVersion(github.updated, "B1".takeIf { choice?.boardId != null }, "C1".takeIf { choice?.boardId != null }, "F1".takeIf { choice?.boardId != null }, github.column.takeIf { choice?.boardId != null })
    fun call(name: String = TOOL_ISSUE_CHANGE, args: JsonObjectBuilder.() -> Unit): JsonObject =
      talk.issues(talk.facts(id)!!, name, buildJsonObject { if (name == TOOL_ISSUE_CHANGE) put("request_id", "r${n++}"); args() }, talk.generationOf(id)!!)
    fun comment(text: String = "@mara the slow part is the tax lookup.") = call { put("act", "comment"); put("number", 92); put("body", text) }
    fun thread() = store.get(id)!!
    fun card() = issueOnCard(thread())!!
    fun lines() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().filter { it.issueEnd != null || it.noBoard }.map { it.text }
    fun messages() = thread().durableMessages.filter { it.state == DurableState.WAITING }.map { it.kind to it.text }
    override fun close() { tools.release(); talk.close() }
  }

  private fun app(body: App.() -> Unit) = withTempHome { home ->
    // The path of a socket has to be short.
    val short = java.nio.file.Files.createTempDirectory(java.nio.file.Path.of("/tmp"), "j3id")
    try { App(short).use { it.body() } } finally { short.toFile().deleteRecursively() }
  }

  private fun text(reply: JsonObject) = reply.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content
  private fun refused(reply: JsonObject) = reply["isError"] == JsonPrimitive(true)

  @Test
  fun `a comment waits for the user, goes once however often it is pressed, and the agent and the chat are told`() = app {
    assertTrue("pending_card" in text(comment()))
    assertEquals("Comment on #92?", asksOnGitHub(thread()))
    assertEquals(listOf<Any?>("Checkout is slow", true, "t1-u"), card().let { listOf(it.issueTitle, it.isPublic, it.sourceKey) })
    assertEquals(0, github.writes.get())
    val id = card().id
    val presses = List(6) { Thread { desk.press(this.id, id, IssueCardAction.CONFIRM) }.apply { start() } }
    presses.forEach { it.join() }
    assertEquals(1, github.writes.get())
    assertEquals(listOf("Commented on #92"), lines())
    assertEquals(DurableKind.USER_PRESSED, messages().single().first)
    assertTrue("Commented on #92" in messages().single().second)
    assertNull(asksOnGitHub(thread()))
    assertEquals(this.id, told.first())
  }

  @Test
  fun `Cancel sends nothing, and the agent hears of it with the next message`() = app {
    comment()
    desk.press(id, card().id, IssueCardAction.CANCEL)
    assertEquals(0, github.writes.get())
    assertEquals(listOf("Not posted. You pressed Cancel."), lines())
    assertEquals(listOf(DurableKind.PASSIVE_NOTE to "Cancelled by the user; nothing was posted."), messages())
  }

  @Test
  fun `Don't ask again counts with the button, for the board that the card names, and ends with it`() = app {
    choice = ProjectBoardChoice("B1", "Shop roadmap", "acme")
    comment()
    assertEquals("Shop roadmap", card().boardTitle)
    desk.press(id, card().id, IssueCardAction.DONT_ASK_AGAIN)
    assertEquals("B1", thread().issueAutoGrant?.boardId)
    // The next one goes at once: a line in the chat, and the answer of the call in place of a message.
    val before = messages().size
    assertTrue("succeeded" in text(comment("Another one")))
    assertEquals(2 to before, github.writes.get() to messages().size)
    assertEquals(2, lines().size)
    // A move is covered as well. In Plan nothing goes.
    assertTrue("succeeded" in text(call { put("act", "move"); put("number", 92); put("column", "Ready for test"); put("version", version) }))
    assertEquals("Ready for test", github.moved)
    store.update(id) { it.copy(permissionMode = PermissionMode.PLAN) }
    assertTrue(refused(comment("In Plan")))
    store.update(id) { it.copy(permissionMode = PermissionMode.SUPERVISED) }
    desk.choose("/work/shop", null)
    assertNull(thread().issueAutoGrant)
    assertTrue("pending_card" in text(comment("Asks again")))
  }

  @Test
  fun `an edit shows the lines that change, and is not saved when the issue changed meanwhile`() = app {
    call { put("act", "edit"); put("number", 92); put("body", "The checkout takes 4 s.\nThe tax lookup takes 3 s."); put("version", version) }
    val state = j3.ui.chat.IssueChangeCardState(card(), PermissionMode.AUTO_ACCEPT_EDITS)
    assertEquals(listOf(" The checkout takes 4 s.", "-We do not know why.", "+The tax lookup takes 3 s."), state.diff!!.map { "${it.sign}${it.text}" })
    github.updated = "2026-12-24T11:00:00Z"
    desk.press(id, card().id, IssueCardAction.CONFIRM)
    assertEquals(0, github.writes.get())
    assertEquals(listOf("Not saved. #92 was changed on GitHub after the agent read it."), lines())
    val end = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().single { it.issueEnd != null }.issueEnd!!
    assertEquals(j3.ui.chat.IssueLink.OPEN, j3.ui.chat.IssueEndState(end, again = false).link)
    assertNull(thread().issueChanges.single().oldBody)
  }

  @Test
  fun `without a connection it can be tried again, and each end is told once`() = app {
    github.fails = GhFailure.NO_NETWORK
    comment()
    val record = card().id
    desk.press(id, record, IssueCardAction.CONFIRM)
    assertEquals(listOf("Not posted. GitHub could not be reached."), lines())
    assertTrue(thread().issueChanges.single().canTryAgain)
    github.fails = null
    desk.press(id, record, IssueCardAction.TRY_AGAIN)
    assertEquals(listOf("Commented on #92"), lines())
    assertEquals(2, messages().size)
    desk.press(id, record, IssueCardAction.TRY_AGAIN)
    desk.recover()
    assertEquals(listOf("the slow part is the tax lookup."), github.comments.map { it.removePrefix("@mara ") })
    assertEquals(2, messages().size)
  }

  @Test
  fun `when GitHub did not answer j3 looks whether it is there, and never sends again`() = app {
    github.fails = GhFailure.TIMED_OUT
    github.madeAnyway = true
    comment()
    desk.press(id, card().id, IssueCardAction.CONFIRM)
    assertEquals(listOf("Commented on #92"), lines())
    github.madeAnyway = false
    comment("Another text")
    desk.press(id, card().id, IssueCardAction.CONFIRM)
    assertEquals("GitHub did not answer in time. The comment may be there: look first.", lines().last())
    assertEquals(2, github.writes.get())
    assertFalse(thread().issueChanges.last().canTryAgain)
    // The same text once more: with a card also in Full access.
    store.update(id) { it.copy(permissionMode = PermissionMode.FULL_ACCESS) }
    comment("Another text")
    assertTrue(card().duplicateWarning)
    assertEquals("The same text may be on #92 already.", j3.ui.chat.IssueChangeCardState(card(), PermissionMode.FULL_ACCESS).duplicateLine)
  }

  @Test
  fun `a card that is there when j3 ends is closed, and one that was being sent is looked for`() = app {
    comment("Waits")
    github.madeAnyway = true
    comment("On its way")
    val sent = thread().issueChanges.last()
    store.setIssueChanges(id) { all -> all.map { if (it.id == sent.id) it.copy(status = IssueChangeStatus.SENDING, sentAt = System.currentTimeMillis()) else it } }
    github.comments += "On its way"
    store.flush(id)
    val next = ThreadStore()
    val short = java.nio.file.Files.createTempDirectory(java.nio.file.Path.of("/tmp"), "j3id")
    talk(next, short).use { talk ->
      talk.issueDesk.recover()
      talk.issueDesk.recover()
    }
    short.toFile().deleteRecursively()
    assertEquals(listOf("Not posted. j3 was closed.", "Commented on #92"), next.transcript(id).filterIsInstance<TranscriptItem.Notice>().filter { it.issueEnd != null }.map { it.text })
    assertEquals(listOf(DurableKind.PASSIVE_NOTE, DurableKind.USER_PRESSED), next.get(id)!!.durableMessages.map { it.kind })
    assertEquals(0, github.writes.get())
  }

  @Test
  fun `the board is asked for once, a pick moves nothing and gives the columns, and none is remembered`() = app {
    fun move() = call { put("act", "move"); put("number", 92); put("column", "Ready for test"); put("version", version) }
    assertTrue("asked" in text(move()))
    val ask = thread().boardAsk!!
    assertEquals("Which GitHub board belongs to shop?", asksOnGitHub(thread()))
    assertEquals("acme · 48 cards · linked to acme/shop", j3.ui.chat.BoardPickerCardState("shop", "acme/shop", ask).facts(ask.boards.single()))
    desk.pick(id, ask.boards.single())
    assertEquals(ProjectBoardChoice("B1", "Shop roadmap", "acme"), choice)
    assertNull(github.moved)
    assertTrue("\"Ready for test\"" in messages().single().second && messages().single().first == DurableKind.USER_PRESSED)
    move()
    assertEquals(listOf("In progress", "Ready for test", "Shop roadmap", "acme"), card().let { listOf(it.fromColumn, it.toColumn, it.boardTitle, it.boardOwner) })
    desk.press(id, card().id, IssueCardAction.CONFIRM)
    assertEquals("Ready for test" to "Moved #92 to Ready for test", github.moved to lines().last())
    // None for the project: said in the chat, and the agent is not asked to ask again.
    desk.choose("/work/shop", null)
    assertTrue(refused(move()))
    assertEquals("Not moved. shop has no board.", lines().last())
    assertNull(thread().boardAsk)
    desk.askForBoard(id)
    assertEquals(1, thread().boardAsk!!.boards.size)
  }

  @Test
  fun `Not now asks no more in this thread, and gh without the right to read boards says so`() = app {
    github.scope = false
    call { put("act", "move"); put("number", 92); put("column", "Ready for test"); put("version", version) }
    assertTrue(thread().boardAsk!!.noRight)
    github.scope = true
    desk.lookAgain(id)
    assertEquals(false to 1, thread().boardAsk!!.let { it.noRight to it.boards.size })
    desk.later(id)
    assertNull(choice)
    assertEquals(DurableKind.PASSIVE_NOTE, messages().single().first)
    assertTrue(refused(call { put("act", "move"); put("number", 92); put("column", "Ready for test"); put("version", version) }))
    assertNull(thread().boardAsk)
  }

  @Test
  fun `the tools are not there in an archived thread, and a review only reads`() = app {
    val facts = talk.facts(id)!!
    assertEquals(issueToolNames, talk.tools(facts) intersect issueToolNames)
    assertTrue((talk.tools(facts.copy(archived = true)) intersect issueToolNames).isEmpty())
    store.update(id) { it.copy(reviewOf = j3.review.ReviewOf("x", "T", "")) }
    assertEquals(setOf(TOOL_ISSUE_LIST, TOOL_ISSUE_READ), talk.tools(facts) intersect issueToolNames)
    assertTrue(refused(comment()))
  }

  @Test
  fun `three can wait, a settled thread and a rewind end what waits, and a press after that sends nothing`() = app {
    repeat(3) { comment("text $it") }
    assertTrue(refused(comment("one more")))
    assertEquals(3, thread().issueChanges.size)
    val first = card().id
    store.update(id) { dropRewoundIssues(it, setOf("t1-u")) }
    assertNull(asksOnGitHub(thread()))
    desk.press(id, first, IssueCardAction.CONFIRM)
    comment("again")
    val last = card().id
    store.setIssueAutoGrant(id, IssueAutoGrant("9", "x", true))
    store.update(id) { it.copy(state = ThreadState.IDLE) }
    j3.ui.settleInStore(store, id, settle = true)
    desk.press(id, last, IssueCardAction.CONFIRM)
    j3.ui.settleInStore(store, id, settle = false)
    assertNull(asksOnGitHub(thread()))
    assertNull(thread().issueAutoGrant)
    assertEquals(0, github.writes.get())
    assertTrue(lines().isEmpty() && messages().isEmpty())
  }

  @Test
  fun `a private repository that is public by the press gets nothing, and a card does not keep the thread from Needs you`() = app {
    github.public = false
    comment()
    assertEquals("Needs you", j3.ui.threadsPanelState(listOf(thread())).groups.single().title)
    assertEquals(listOf(j3.attention.AttentionKind.APPROVAL), j3.attention.attentionEvents(thread().copy(issueChanges = emptyList()), thread()).map { it.kind })
    github.public = true
    desk.press(id, card().id, IssueCardAction.CONFIRM)
    assertEquals(0 to listOf("Not posted. acme/shop is public now."), github.writes.get() to lines())
    assertEquals("Working", j3.ui.threadsPanelState(listOf(thread())).groups.single().title)
  }

  @Test
  fun `while it is being sent the card says so, and Cancel comes too late`() = app {
    comment()
    val inside = CountDownLatch(1)
    val on = CountDownLatch(1)
    github.before = { inside.countDown(); on.await(5, TimeUnit.SECONDS) }
    val record = card().id
    val press = Thread { desk.press(id, record, IssueCardAction.CONFIRM) }.apply { start() }
    assertTrue(inside.await(5, TimeUnit.SECONDS))
    assertTrue(j3.ui.chat.IssueChangeCardState(card(), PermissionMode.SUPERVISED).posting)
    val cancel = Thread { desk.press(id, record, IssueCardAction.CANCEL) }.apply { start() }
    on.countDown()
    press.join()
    cancel.join()
    assertEquals(listOf("Commented on #92"), lines())
  }
}
