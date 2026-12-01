package j3.ui.windows

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.sessions.ThreadSession
import j3.sessions.answer
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.visibleItems
import j3.ui.chat.DraftState
import j3.ui.chat.PlanFoot
import j3.ui.chat.planWindowAvailable
import j3.ui.chat.threadPlan
import j3.withTempHome
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Task Z.11: the Plan window against a session of the Replay agent (review focus 1 and 4 of the plan of phase 8). */
class PlanWindowSessionTest {
  private class Side(val store: ThreadStore, val id: String, val session: ThreadSession) {
    fun thread() = store.get(id)
    fun items() = visibleItems(store.transcript(id))
    fun front() = planFront(thread(), items(), AgentDefinitions.replay)
    suspend fun openReview(): TranscriptItem.Permission = withTimeout(10_000) {
      var open: TranscriptItem.Permission?
      do { open = items().filterIsInstance<TranscriptItem.Permission>().firstOrNull { !it.resolved }; if (open == null) delay(10) } while (open == null)
      open
    }
  }

  private fun side(store: ThreadStore, background: kotlinx.coroutines.CoroutineScope): Side {
    val id = store.create("/repo", AgentDefinitions.replay.id, null, "New thread").id
    return Side(store, id, ThreadSession(id, store, AgentDefinitions.replay, background).also { it.savesPlans = false })
  }

  @Test
  fun `approving from the window leaves the thread in the mode the window named, which is the mode the same answer gives on the card`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      // What the window offers for a thread that came to planning from Auto-accept edits, read once.
      val probe = side(store, background)
      probe.session.selectPermissionMode(PermissionMode.AUTO_ACCEPT_EDITS)
      probe.session.selectPermissionMode(PermissionMode.PLAN)
      val probing = launch { probe.session.send("plan") }
      probe.openReview()
      val offered = (probe.front()!!.foot as PlanFoot.Choose)
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, offered.chosen.mode)
      assertTrue(offered.choices.size >= 2)
      probe.session.stop()
      probing.join()
      for (choice in offered.choices) {
        // By the window: the key and the revision of the review it holds, and the answer of the chosen mode.
        val byWindow = side(store, background)
        byWindow.session.selectPermissionMode(PermissionMode.AUTO_ACCEPT_EDITS)
        byWindow.session.selectPermissionMode(PermissionMode.PLAN)
        val one = launch { byWindow.session.send("plan") }
        byWindow.openReview()
        val held = byWindow.front()!!
        val review = held.plan.review!!
        assertEquals(choice, (held.foot as PlanFoot.Choose).choices.single { it.choiceId == choice.choiceId })
        byWindow.session.answer(review.key, choice.choiceId, review.revision)
        one.join()
        // By the card: the same answer, pressed there.
        val byCard = side(store, background)
        byCard.session.selectPermissionMode(PermissionMode.AUTO_ACCEPT_EDITS)
        byCard.session.selectPermissionMode(PermissionMode.PLAN)
        val two = launch { byCard.session.send("plan") }
        byCard.session.answer(byCard.openReview().key, choice.choiceId)
        two.join()
        // The mode the window named is the mode the thread has, and it is the card's: nothing but the session's own rule wrote it.
        assertEquals(choice.mode, byWindow.thread()!!.permissionMode, choice.choiceId)
        assertEquals(byCard.thread()!!.permissionMode to byCard.thread()!!.modeBeforePlan, byWindow.thread()!!.permissionMode to byWindow.thread()!!.modeBeforePlan, choice.choiceId)
        // Approved: the window holds the plan still, and offers no answer any more.
        val after = byWindow.front()!!
        assertEquals(DraftState.APPROVED to PlanFoot.None, after.plan.draft!!.state to after.foot)
      }
    }
  }

  @Test
  fun `a review that was answered since the window read it is not answered again from the window`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val f = side(store, background)
      f.session.selectPermissionMode(PermissionMode.PLAN)
      val turn = launch { f.session.send("plan") }
      f.openReview()
      val held = f.front()!!
      val review = held.plan.review!!
      // Sent back on the card; the window still holds what it read before.
      f.session.answer(review.key, "keep-planning")
      turn.join()
      assertEquals(PermissionMode.PLAN, f.thread()!!.permissionMode)
      f.session.answer(review.key, (held.foot as PlanFoot.Choose).chosen.choiceId, review.revision)
      assertEquals(PermissionMode.PLAN, f.thread()!!.permissionMode)
      assertEquals("keep-planning", f.items().filterIsInstance<TranscriptItem.Permission>().single().chosenId)
    }
  }

  @Test
  fun `the window is on its stripe while the thread in front has a plan, and goes with the plan and with the thread`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val f = side(store, background)
      val other = side(store, background)
      fun available(side: Side) = planWindowAvailable(side.thread()?.let { threadPlan(side.items()) })
      // No plan yet: not on the stripe.
      assertFalse(available(f))
      assertNull(f.front())
      f.session.selectPermissionMode(PermissionMode.PLAN)
      val turn = launch { f.session.send("plan") }
      f.openReview()
      // With the plan: there, for this thread, and not for another thread that comes in front.
      assertTrue(available(f))
      val held = f.front()!!
      assertEquals(held, frontFor(f.id, held))
      assertNull(frontFor(other.id, held))
      assertNull(frontFor(null, held))
      assertFalse(available(other))
      // Sent back: the draft is no plan any more, and the window goes.
      f.session.answer(held.plan.review!!.key, "keep-planning")
      turn.join()
      assertFalse(available(f))
      assertNull(f.front())
      // A new draft brings it back; the thread is deleted, and it goes with the thread.
      val again = launch { f.session.send("plan") }
      f.openReview()
      assertTrue(available(f))
      f.session.stop()
      again.join()
      store.delete(f.id)
      assertFalse(available(f))
      assertNull(planFront(store.get(f.id), emptyList(), AgentDefinitions.replay))
    }
  }
}
