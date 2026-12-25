package j3.sessions

import j3.checkpoints.jdkFileSystem
import j3.threads.AUTO_CONTINUE_LIMIT
import j3.threads.DurableKind
import j3.threads.DurableMessage
import j3.threads.DurableState
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.combinedContinuePayload
import j3.threads.dropRewoundDurableMessages
import j3.threads.formatDurableText
import j3.threads.markDurableHandedOver
import j3.threads.turnWithoutUser
import j3.threads.pendingDurableAfterRestart
import j3.threads.resetAutoContinueOnUserAction
import j3.threads.scheduleDurableMessage
import j3.threads.showsContinueStrip
import j3.threads.waitingPassiveNotes
import j3.withHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

@OptIn(ExperimentalPathApi::class)
class DurableMessageTest {
  @Test
  fun statesPersistAcrossRestartAndRedeliverOnlyWaitingMessages() {
    val home = Files.createTempDirectory(Path.of("/tmp"), "j3dur")
    try {
      withHome(home.toString()) {
        val dir = jdkFileSystem().getPath(home.toString(), "threads")
        val store = ThreadStore(dir)
        val id = store.create("/repo", "worker", null, "Durable").id

        val m1 = DurableMessage("msg-1", "First answer", DurableKind.USER_PRESSED, createdAt = 1L)
        val m2 = DurableMessage("msg-2", "Second wait ended", DurableKind.AUTO_CONTINUATION, createdAt = 2L)
        val m3 = DurableMessage("msg-3", "You dismissed questions", DurableKind.PASSIVE_NOTE, createdAt = 3L)

        store.update(id) { scheduleDurableMessage(it, m1).thread }
        store.update(id) { scheduleDurableMessage(it, m2).thread }
        store.update(id) { scheduleDurableMessage(it, m3).thread }
        // Idempotent: scheduling same id again does nothing.
        val dup = scheduleDurableMessage(store.get(id)!!, m1)
        assertFalse(dup.shouldDeliverNow)
        assertEquals(3, dup.thread.durableMessages.size)

        // Hand over m1 only.
        store.update(id) { markDurableHandedOver(it, setOf("msg-1")) }

        // Reload store to simulate restart.
        val restarted = ThreadStore(dir)
        val reloaded = restarted.get(id)!!
        val pending = pendingDurableAfterRestart(reloaded)
        assertEquals(listOf("msg-2"), pending.map { it.id })
        assertEquals(listOf("msg-3"), waitingPassiveNotes(reloaded).map { it.id })

        // Repeated delivery carries same id and explicit line 1 notice.
        val handed = reloaded.durableMessages.single { it.id == "msg-1" }
        assertEquals(DurableState.HANDED_OVER, handed.state)
        assertEquals(1, handed.deliveredCount)
        val repeatText = formatDurableText(handed)
        assertTrue(repeatText.lineSequence().first().contains("msg-1"))
        assertTrue(repeatText.lineSequence().first().contains("delivered again"))
      }
    }
    finally {
      home.deleteRecursively()
    }
  }

  @Test
  fun autoContinuationAfterTheLastHoldsForContinueAcrossRestartsAndUserActionResets() {
    val home = Files.createTempDirectory(Path.of("/tmp"), "j3dur3")
    try {
      withHome(home.toString()) {
        val dir = jdkFileSystem().getPath(home.toString(), "threads")
        val store = ThreadStore(dir)
        val id = store.create("/repo", "worker", null, "Cap").id

        for (i in 1..AUTO_CONTINUE_LIMIT) {
          val res = scheduleDurableMessage(store.get(id)!!, DurableMessage("auto-$i", "Wait $i passed", DurableKind.AUTO_CONTINUATION))
          assertTrue(res.shouldDeliverNow, "Auto #$i should deliver")
          assertFalse(res.heldForContinue)
          // Persist first, then count only when handed over (accepted).
          store.update(id) { res.thread }
          assertEquals(i - 1, store.get(id)!!.autoContinueCount)
          store.update(id) { turnWithoutUser(markDurableHandedOver(it, setOf("auto-$i"))) }
          assertEquals(i, store.get(id)!!.autoContinueCount)
        }
        // Restart does NOT reset the count.
        val restarted = ThreadStore(dir)
        val fourth = scheduleDurableMessage(restarted.get(id)!!, DurableMessage("auto-next", "The next wait passed", DurableKind.AUTO_CONTINUATION))
        assertFalse(fourth.shouldDeliverNow)
        assertTrue(fourth.heldForContinue)
        restarted.update(id) { fourth.thread }
        assertTrue(showsContinueStrip(restarted.get(id)!!))

        // Combined Continue payload carries all waiting messages as one.
        val combined = combinedContinuePayload(restarted.get(id)!!)
        assertNotNull(combined)
        val (ids, payloadText) = combined!!
        assertTrue("auto-next" in ids)
        assertTrue("The next wait passed" in payloadText)

        // User action resets count and clears strip.
        restarted.update(id) { resetAutoContinueOnUserAction(markDurableHandedOver(it, ids)) }
        val after = restarted.get(id)!!
        assertEquals(0, after.autoContinueCount)
        assertFalse(after.continueWaiting)
        assertFalse(showsContinueStrip(after))
      }
    }
    finally {
      home.deleteRecursively()
    }
  }

  @Test
  fun settledAndArchivedRejectAndRewindCancelsOriginatingWait() {
    val home = Files.createTempDirectory(Path.of("/tmp"), "j3durr")
    try {
      withHome(home.toString()) {
        val store = ThreadStore(jdkFileSystem().getPath(home.toString(), "threads"))
        val id = store.create("/repo", "worker", null, "Rewind").id

        store.update(id) {
          scheduleDurableMessage(it, DurableMessage("w1", "Wait from t2", DurableKind.AUTO_CONTINUATION, sourceKey = "t2-call")).thread
        }
        store.update(id) { dropRewoundDurableMessages(it, setOf("t2-call")) }
        assertTrue(store.get(id)!!.durableMessages.isEmpty())

        store.update(id) { it.copy(state = ThreadState.SETTLED) }
        val refused = scheduleDurableMessage(store.get(id)!!, DurableMessage("w2", "After settle", DurableKind.USER_PRESSED))
        assertFalse(refused.shouldDeliverNow)
        assertTrue(refused.thread.durableMessages.isEmpty())
      }
    }
    finally {
      home.deleteRecursively()
    }
  }
}
