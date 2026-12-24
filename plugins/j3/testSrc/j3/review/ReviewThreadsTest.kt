package j3.review

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.ui.right.ChangeScope
import j3.withTempHome
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReviewThreadsTest {
  @Test
  fun `one press makes one read-only thread in the same folder that is sent the review prompt, and a second press opens it`() = withTempHome { _ ->
    val store = ThreadStore()
    val reviewed = store.create("/repo/j3", "claude", null, "Fix paste into composer")
    val ask = ReviewAsk(reviewed.id, reviewed.title, ChangeScope.BRANCH, "main", 18, reviewed.workDir)
    val sent = ArrayList<Pair<String, String>>()
    val seen = ArrayList<Boolean>()
    store.onThread = { _, now -> if (now.id != reviewed.id) seen += now.isReview }
    val first = startReview(store, ask, AgentDefinitions.replay, "Branch vs main") { id, prompt -> sent += id to prompt }!!
    assertTrue(first.made)
    val review = store.get(first.threadId)!!
    assertEquals("Review: Fix paste into composer", review.title)
    assertEquals("/repo/j3", review.projectPath)
    assertNull(review.worktreePath)
    assertFalse(review.wantsWorktree)
    assertEquals(ReviewOf(reviewed.id, "Fix paste into composer", "Branch vs main · 18 files"), review.reviewOf)
    // One write: nobody ever sees it as an ordinary thread. It is the program that was picked.
    assertEquals(review.createdAt, review.updatedAt)
    assertEquals(j3.threads.AgentIdentity("replay"), review.openingAs)
    // Also by the agent of the thread itself it is a thread of its own, with no session of that one.
    store.update(reviewed.id) { it.copy(sessionId = "s-of-the-thread") }
    assertEquals(null, store.get(first.threadId)!!.sessionId)
    assertEquals(emptyList<Boolean>(), seen, "no second write")
    assertNull(review.reviewer)
    assertEquals(listOf(first.threadId to reviewPrompt(ask)), sent)
    val again = startReview(store, ask, AgentDefinitions.replay, "Branch vs main") { id, prompt -> sent += id to prompt }!!
    assertEquals(ReviewStarted(first.threadId, made = false), again)
    assertEquals(1, sent.size)
    assertEquals(2, store.list().size)
    // Settled, the review is no longer open: the next press makes another.
    store.update(first.threadId) { it.copy(state = ThreadState.SETTLED) }
    assertTrue(startReview(store, ask, AgentDefinitions.replay, "Branch vs main") { _, _ -> }!!.made)
  }

  @Test
  fun `a reviewer with a Plan mode reviews in Plan, one without in Supervised`() {
    assertEquals(PermissionMode.PLAN, reviewMode(AgentDefinitions.replay, null))
    val plain = j3.agents.AgentDefinition("plain", "Plain", connect = { error("not started") })
    assertEquals(PermissionMode.SUPERVISED, reviewMode(plain, null))
  }

  @Test
  fun `the reviewed thread gone, a press makes nothing`() = withTempHome { _ ->
    val store = ThreadStore()
    assertNull(startReview(store, ReviewAsk("gone", "Gone", ChangeScope.UNCOMMITTED, null, 2, "/repo"), AgentDefinitions.replay, "Uncommitted") { _, _ -> })
    assertEquals(0, store.list().size)
  }

  @Test
  fun `the findings are the reviewer's last answer as a quote, and nothing without one`() {
    val items = listOf(TranscriptItem.UserMessage("t1-u", "review", seconds = 3), TranscriptItem.AgentMessage("t1-m", "a.kt:3 is wrong\n> sure"))
    val quote = findingsQuote("Review: Fix paste", 1, items)!!
    assertTrue(quote.lines().all { it.startsWith(">") }, quote)
    assertTrue(quote.startsWith("> From \"Review: Fix paste\" · turn 1"), quote)
    assertNull(findingsQuote("Review: Fix paste", null, emptyList()))
  }

  @Test
  fun `the head line and its note`() {
    assertEquals("Branch vs main · 18 files", reviewNote("Branch vs main", 18))
    assertEquals("Uncommitted · 1 file", reviewNote("Uncommitted", 1))
    assertEquals("Review of" to " · Branch vs main · 18 files · read-only · Codex", reviewHead(ReviewOf("x", "Fix", "Branch vs main · 18 files"), "Codex"))
  }

  @Test
  fun `the review thread keeps its title when its first message goes`() = withTempHome { _ ->
    agentTest { background ->
      val store = ThreadStore()
      val reviewed = store.create("/repo", "replay", null, "Fix paste")
      val made = startReview(store, ReviewAsk(reviewed.id, "Fix paste", ChangeScope.UNCOMMITTED, null, 2, "/repo"), AgentDefinitions.replay, "Uncommitted") { _, _ -> }!!
      val session = j3.sessions.ThreadSession(made.threadId, store, AgentDefinitions.replay, background)
      session.send(reviewPrompt(ReviewAsk(reviewed.id, "Fix paste", ChangeScope.UNCOMMITTED, null, 2, "/repo")))
      assertEquals("Review: Fix paste", store.get(made.threadId)?.title)
      assertTrue(store.transcript(made.threadId).any { it is TranscriptItem.AgentMessage && "Composer.kt" in it.text })
    }
  }

  @Test
  fun `Codex on 4786efb76e - a review thread of a pull request is a review as any, read-only, its title kept, and no allow rule answers in it`() = withTempHome { home ->
    agentTest { background ->
      val store = ThreadStore()
      val project = java.nio.file.Files.createDirectories(home.toRealPath().resolve("p"))
      val pull = j3.pulls.Pull(45, "Fix paste", j3.pulls.PullState.OPEN, false, "j3/paste-fix", "main", "https://github.com/o/n/pull/45", null)
      val made = j3.ui.chat.makePullReview(store, project.toString(), AgentDefinitions.replay, pull, "o/n")
      assertTrue(store.get(made)!!.isReview)
      val session = j3.sessions.ThreadSession(made, store, AgentDefinitions.replay, background)
      session.selectPermissionMode(PermissionMode.FULL_ACCESS)
      assertEquals(PermissionMode.PLAN, store.get(made)?.permissionMode)
      assertNull(j3.permissions.rules.AllowRulesStore(j3.permissions.rules.allowRulesFile()).add(project.toString(), "gradlew test*"))
      val turn = background.launch { session.send("run: ./gradlew test") }
      val asked = withTimeout(10_000) {
        var p: TranscriptItem.Permission?
        do { p = store.transcript(made).filterIsInstance<TranscriptItem.Permission>().firstOrNull(); if (p == null) delay(20) } while (p == null)
        p
      }
      delay(300)
      assertNull(store.transcript(made).filterIsInstance<TranscriptItem.Permission>().single { it.key == asked.key }.chosenId)
      session.stop()
      turn.join()
      assertEquals("Review PR #45: Fix paste", store.get(made)?.title)
    }
  }

  @Test
  fun `a review thread stays read-only, no mode but Plan and Supervised is taken, an accepted plan goes on in Supervised, and no allow rule answers in it`() = withTempHome { home ->
    agentTest { background ->
      val store = ThreadStore()
      val project = java.nio.file.Files.createDirectories(home.toRealPath().resolve("p"))
      val reviewed = store.create(project.toString(), "replay", null, "Fix paste")
      val made = startReview(store, ReviewAsk(reviewed.id, "Fix paste", ChangeScope.UNCOMMITTED, null, 2, project.toString()), AgentDefinitions.replay, "Uncommitted") { _, _ -> }!!
      val session = j3.sessions.ThreadSession(made.threadId, store, AgentDefinitions.replay, background)
      session.selectPermissionMode(PermissionMode.FULL_ACCESS)
      session.selectPermissionMode(PermissionMode.AUTO_ACCEPT_EDITS)
      assertEquals(PermissionMode.PLAN, store.get(made.threadId)?.permissionMode)
      session.selectPermissionMode(PermissionMode.SUPERVISED)
      assertEquals(PermissionMode.SUPERVISED, store.get(made.threadId)?.permissionMode)
      // j3's allow rule does not answer in a review thread.
      assertNull(j3.permissions.rules.AllowRulesStore(j3.permissions.rules.allowRulesFile()).add(project.toString(), "gradlew test*"))
      val turn = background.launch { session.send("run: ./gradlew test") }
      val asked = withTimeout(10_000) {
        var p: TranscriptItem.Permission?
        do { p = store.transcript(made.threadId).filterIsInstance<TranscriptItem.Permission>().firstOrNull(); if (p == null) delay(20) } while (p == null)
        p
      }
      delay(300)
      assertNull(store.transcript(made.threadId).filterIsInstance<TranscriptItem.Permission>().single { it.key == asked.key }.chosenId)
      session.stop()
      turn.join()
    }
  }

  @Test
  fun `the review of a review, and of the last turn alone, is not offered, and since the start names the commit`() {
    assertEquals(false, reviewOffered(j3.ui.right.ChangeScope.THIS_TURN, isReview = false).first)
    assertEquals(false, reviewOffered(j3.ui.right.ChangeScope.UNCOMMITTED, isReview = true).first)
    assertEquals(true to null, reviewOffered(j3.ui.right.ChangeScope.SINCE_START, isReview = false))
    val prompt = reviewPromptFor(ReviewAsk("t", "Fix", ChangeScope.SINCE_START, null, 2, "/repo"), startCommit = "abc1234")
    assertTrue(prompt.endsWith("The thread started at commit abc1234: compare the folder with it."), prompt)
    assertEquals(reviewPrompt(ReviewAsk("t", "Fix", ChangeScope.UNCOMMITTED, null, 2, "/repo")), reviewPromptFor(ReviewAsk("t", "Fix", ChangeScope.UNCOMMITTED, null, 2, "/repo"), "abc1234"))
  }

  @Test
  fun `no turn ending anywhere starts a review`() = withTempHome { _ ->
    agentTest { background ->
      val store = ThreadStore()
      val thread = store.create("/repo", "replay", null, "Work")
      store.update(thread.id) { it.copy(permissionMode = PermissionMode.FULL_ACCESS) }
      val session = j3.sessions.ThreadSession(thread.id, store, AgentDefinitions.replay, background)
      session.send("count")
      withTimeout(5_000) { while (store.get(thread.id)?.state == ThreadState.WORKING) delay(20) }
      delay(300)
      assertEquals(listOf(thread.id), store.list().map { it.id })
    }
  }
}

class ReviewRowsTest {
  private fun row(id: String) = j3.ui.ThreadRow(id, id, "")

  @Test
  fun `a review row stands right under the thread it reviews and is marked, and stays where it was without it`() {
    val rows = listOf(row("r"), row("a"), row("b"))
    assertEquals(listOf("a" to false, "r" to true, "b" to false), j3.ui.reviewsUnder(rows, mapOf("r" to "a")).map { it.threadId to it.reviews })
    assertEquals(listOf("r" to false, "b" to false), j3.ui.reviewsUnder(listOf(row("r"), row("b")), mapOf("r" to "a")).map { it.threadId to it.reviews })
  }
}
