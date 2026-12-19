package j3.threads

import j3.J3Paths
import j3.permissions.PermissionMode
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DecisionsTest {
  private val ask = ThreadDecision(UUID.randomUUID().toString(), "Which layout?", listOf("List", "Grid"), "Files", 10L, 1)

  private fun ThreadStore.createThread() = create("/repo", "replay", null, "Files", permissionMode = PermissionMode.PLAN).id

  private fun ThreadStore.request(id: String, choice: ThreadDecision = ask) =
    askDecision(id, choice, transcriptRevision(id)) { true }

  @Test
  fun choicesSurviveRestartAndDoNotChangePermissionsOrWaitForAnAnswer() = withTempHome {
    val store = ThreadStore()
    val id = store.createThread()
    val running = store.update(id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 1) }
    assertEquals(DecisionEntry(ask, null), store.request(id))
    assertEquals(running, store.get(id))
    val reopened = ThreadStore()
    val interrupted = reopened.get(id)
    assertEquals(listOf(DecisionEntry(ask, null)), decisions(reopened.transcript(id)))
    assertTrue(reopened.answerDecision(id, ask, "  Other\nlayout\tplease  ", 15))
    assertEquals(interrupted, reopened.get(id))
    val items = ThreadStore().transcript(id)
    val reply = DecisionReply(ask.id, "Other\nlayout\tplease", 15)
    assertEquals(listOf(DecisionEntry(ask, reply)), decisions(items))
    assertTrue(items.all { it is TranscriptItem.Notice && "layout" !in it.text })
  }

  @Test
  fun retriesReuseThePendingChoiceBeforeCheckingTheRevisionOrLimit() = withTempHome {
    val store = ThreadStore()
    val id = store.createThread()
    val initial = store.transcriptRevision(id)
    val first = checkNotNull(store.request(id))
    val second = ask.copy(id = "b", context = "Search")
    val third = ask.copy(id = "c", options = emptyList())
    val fourth = ask.copy(id = "d", question = "Which theme?")
    assertNull(store.askDecision(id, second, initial) { true })
    assertEquals(second, store.request(id, second)?.decision)
    assertEquals(third, store.request(id, third)?.decision)
    assertNull(store.request(id, fourth))
    val retry = ask.copy(id = "e", turn = 2, askedAt = 12)
    assertNull(store.askDecision(id, retry, initial) { false })
    assertEquals(first, store.askDecision(id, retry, initial) { true })
    assertEquals(listOf(ask, second, third), decisions(store.transcript(id)).map { it.decision })
    assertTrue(store.answerDecision(id, ask, null, 13))
    assertEquals(fourth, store.request(id, fourth)?.decision)
    val saved = decisions(ThreadStore().transcript(id))
    assertEquals(DecisionReply(ask.id, null, 13), saved.first().reply)
    assertEquals(3, saved.count { it.reply == null })
  }

  @Test
  fun aCutCanRestoreTheQuestionOrRemoveItEntirely() = withTempHome {
    val store = ThreadStore()
    val id = store.createThread()
    checkNotNull(store.request(id))
    val prompt = store.transcript(id).single()
    assertTrue(store.answerDecision(id, ask, "Grid", 14))
    val first = store.transcript(id).last()
    assertTrue(store.appendFlushed(id, TranscriptItem.Cut("cut1", first.key, 15)))
    assertNull(decisions(store.transcript(id)).single().reply)
    assertTrue(store.answerDecision(id, ask, "List", 16))
    assertNotEquals(first.key, store.transcript(id).last().key)
    assertEquals("List", decisions(ThreadStore().transcript(id)).single().reply?.answer)
    assertFalse(store.answerDecision(id, ask, "Grid", 17))
    assertEquals("List", decisions(store.transcript(id) + first).single().reply?.answer)
    assertTrue(store.appendFlushed(id, TranscriptItem.Cut("cut2", prompt.key, 17)))
    assertTrue(decisions(store.transcript(id)).isEmpty())
    assertFalse(store.answerDecision(id, ask, "Grid", 18))
    assertNull(store.request(id))
    assertTrue(decisions(ThreadStore().transcript(id)).isEmpty())
  }

  @Test
  fun onlyTheFirstReplyToTheExactQuestionIsAccepted() = withTempHome {
    val store = ThreadStore()
    val id = store.createThread()
    checkNotNull(store.request(id))
    assertFalse(store.answerDecision(store.createThread(), ask, "List", 12))
    assertFalse(store.answerDecision(id, ask.copy(context = "Settings"), "Grid", 12))
    for (invalid in listOf(" ", "x".repeat(1001), "Hi\u0000", "a\rb", "\u001b[31m", "a\u0085b", "\ud800", "\udc00")) {
      assertFalse(store.answerDecision(id, ask, invalid, 12))
    }
    val start = CountDownLatch(1)
    val replies = listOf("Grid", null, "Other", "List").map { answer ->
      CompletableFuture.supplyAsync {
        start.await()
        store.answerDecision(id, ask, answer, 14)
      }
    }
    start.countDown()
    assertEquals(1, replies.count { it.get(5, TimeUnit.SECONDS) })
    assertEquals(2, ThreadStore().transcript(id).size)
    assertFalse(store.answerDecision(id, ask, "Grid", 15))
  }

  @Test
  fun refuseSettledArchivedDeletedAndUnreadableThreads() = withTempHome {
    val store = ThreadStore(deleteCheckpoints = {})
    val id = store.createThread()
    checkNotNull(store.request(id))
    fun refused() {
      assertNull(store.request(id))
      assertFalse(store.answerDecision(id, ask, "List", 13))
    }
    store.update(id) { it.copy(state = ThreadState.SETTLED) }
    refused()
    store.update(id) { it.copy(archivedAt = 12) }
    refused()
    store.delete(id)
    refused()
    val other = store.createThread()
    Files.createDirectory(J3Paths.threads().resolve(other).resolve("transcript.jsonl"))
    assertNull(store.request(other))
    assertFalse(store.answerDecision(other, ask, null, 14))
    assertNull(store.transcriptInMemory(other))
  }

  @Test
  fun aFutureOrCorruptRowCouldContainAReply() = withTempHome {
    val store = ThreadStore()
    val id = store.createThread()
    checkNotNull(store.request(id))
    val file = J3Paths.threads().resolve(id).resolve("transcript.jsonl")
    Files.writeString(file, """{"type":"NewReply"}""" + "\n", StandardOpenOption.APPEND)
    val reopened = ThreadStore()
    assertNull(reopened.request(id))
    assertFalse(reopened.answerDecision(id, ask, "Grid", 14))
    assertEquals(2, Files.readAllLines(file).size)
  }

  @Test
  fun aFailedWriteLeavesTheChoiceOpen() = withTempHome {
    val store = ThreadStore()
    val id = store.createThread()
    checkNotNull(store.request(id))
    val file = J3Paths.threads().resolve(id).resolve("transcript.jsonl")
    val backup = file.resolveSibling("saved")
    Files.move(file, backup)
    Files.createDirectory(file)
    assertFalse(store.answerDecision(id, ask, "List", 13))
    assertNull(decisions(store.transcript(id)).single().reply)
    Files.delete(file)
    Files.move(backup, file)
    assertTrue(store.answerDecision(id, ask, "Grid", 14))
    assertEquals("Grid", decisions(ThreadStore().transcript(id)).single().reply?.answer)
  }
}
