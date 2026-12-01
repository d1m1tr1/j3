package j3.ui.chat

import j3.agents.PermissionChoice
import j3.agents.PlanEntry
import j3.agents.ToolStatus
import j3.threads.TranscriptItem
import j3.threads.visibleItems
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ThreadPlanTest {
  private val approve = PermissionChoice("exit-plan-default", "Yes, approve edits by hand", allows = true, once = true)
  private val keep = PermissionChoice("keep-planning", "Keep planning", allows = false, once = true)
  private val replayText = "## Plan: links that expire\n\n1. Add `expires_at` in migration `0042`\n2. Check the expiry in `ShareLink.resolve`\n3. Test both sides of the **7-day** edge\n\nNothing is changed until you accept."

  private fun user(n: Int) = TranscriptItem.UserMessage("u$n", "message $n")

  /** The review [n] with its tool call, which holds the plan [text] and arrived at [at]. */
  private fun review(n: Int, text: String = "1. Step of draft $n", chosen: String? = null, resolved: Boolean = false, at: Long? = n * 1_000L): List<TranscriptItem> = listOf(
    TranscriptItem.ToolCall("tool-$n", "Ready to code?", "switch_mode", ToolStatus.PENDING, output = text, startedAt = at),
    TranscriptItem.Permission("review-$n", "tool-$n", "Ready to code?", listOf(approve, keep), chosen, resolved, kind = "switch_mode"),
  )
  private fun steps(n: Int, vararg entries: Pair<String, Boolean>, at: Long? = null) = TranscriptItem.Plan("t$n-plan", entries.map { PlanEntry(it.first, it.second) }, at)

  @Test
  fun `each plan review is a draft, numbered from 1 and from 1 again after one that was approved`() {
    val items = listOf(user(1)) + review(1, chosen = "keep-planning", resolved = true) + user(2) + review(2, chosen = "exit-plan-default", resolved = true) +
                user(3) + review(3, resolved = true) + user(4) + review(4)
    assertEquals(
      listOf(
        PlanDraft(1, "review-1", "1. Step of draft 1", DraftState.SENT_BACK, 1_000, null),
        PlanDraft(2, "review-2", "1. Step of draft 2", DraftState.APPROVED, 2_000, null),
        // After an approval the planning starts again. A review that was dismissed is a draft too.
        PlanDraft(1, "review-3", "1. Step of draft 3", DraftState.DISMISSED, 3_000, null),
        PlanDraft(2, "review-4", "1. Step of draft 4", DraftState.OPEN, 4_000, null),
      ),
      planDrafts(items),
    )
    // No review, no draft. A request that is no plan review is none.
    assertEquals(emptyList<PlanDraft>(), planDrafts(listOf(user(1), steps(1, "a" to false))))
    val command = TranscriptItem.Permission("p", "tool-x", "Run it?", listOf(approve, keep), kind = "execute")
    assertEquals(emptyList<PlanDraft>(), planDrafts(listOf(user(1), command)))
    // A review without a tool call has its own words after the question as its plan, and no time.
    val bare = TranscriptItem.Permission("review-9", "none", "Ready?\n1. One\n2. Two", listOf(approve, keep), kind = "switch_mode")
    assertEquals(listOf(PlanDraft(1, "review-9", "1. One\n2. Two", DraftState.OPEN, null, null)), planDrafts(listOf(bare)))
    assertEquals(null, planDrafts(review(1, at = null)).single().at)
  }

  @Test
  fun `a rewind that hides a review takes its draft away`() {
    val items = listOf(user(1)) + review(1, chosen = "keep-planning", resolved = true) + user(2) + review(2) + TranscriptItem.Cut("cut-1", "u2", 9_000)
    assertEquals(listOf(1 to "review-1"), planDrafts(visibleItems(items)).map { it.number to it.key })
    // The draft that was sent back is no plan of the thread: nothing is open or approved.
    assertNull(threadPlan(visibleItems(items)))
  }

  @Test
  fun `the plan of a thread is its newest draft that is open or approved, with the agent's steps or those of its text`() {
    // An open draft, and no step list of the agent: the steps are the list of the text, none done, and nothing is ticked.
    val open = listOf(user(1)) + review(1, replayText)
    val plan = threadPlan(open)!!
    assertEquals(1 to DraftState.OPEN, plan.draft!!.number to plan.draft!!.state)
    assertEquals("links that expire", plan.title)
    assertEquals(listOf("Add `expires_at` in migration `0042`", "Check the expiry in `ShareLink.resolve`", "Test both sides of the **7-day** edge").map { PlanEntry(it, false) }, plan.steps)
    assertEquals(false, plan.ticked)
    assertEquals("review-1", plan.review?.key)
    // Approved, and the agent lists its steps as it builds: those, with its ticks. No review waits.
    val building = listOf(user(1)) + review(1, replayText, chosen = "exit-plan-default", resolved = true) + steps(1, "Add the column" to true, "Check the expiry" to false)
    val built = threadPlan(building)!!
    assertEquals(DraftState.APPROVED, built.draft!!.state)
    assertEquals(listOf(PlanEntry("Add the column", true), PlanEntry("Check the expiry", false)), built.steps)
    assertEquals(true, built.ticked)
    assertNull(built.review)
    // Task Z.8: a list of the turn of the review that was sent before it is older than the draft, and is not its steps:
    // the draft's own text is read. Also a list that does not say when it was written, and one written in the same moment.
    val fromText = listOf("Add `expires_at` in migration `0042`", "Check the expiry in `ShareLink.resolve`", "Test both sides of the **7-day** edge") to false
    for (at in listOf(null, 500L, 1_000L)) {
      val before = listOf(user(1), steps(1, "One" to false, "Two" to false, at = at)) + review(1, replayText)
      assertEquals(fromText, threadPlan(before)!!.let { it.steps.map { step -> step.text } to it.ticked }, "at $at")
    }
    // The same list written again after the draft came keeps its place in the conversation, and is the draft's: the agent ticks it as it builds.
    val ticked = listOf(user(1), steps(1, "One" to true, "Two" to false, at = 5_000)) + review(1, replayText, chosen = "exit-plan-default", resolved = true)
    assertEquals(listOf("One", "Two") to true, threadPlan(ticked)!!.let { it.steps.map { step -> step.text } to it.ticked })
    // Codex on Z.8: the list was first written before a draft that was sent back, and is written again after the
    // second draft of the same turn came: it stands before both reviews, and is the second draft's.
    val rewritten = listOf(user(1), steps(1, "A" to true, "B" to false, at = 9_000)) + review(1, chosen = "keep-planning", resolved = true) + review(2, "1. B one\n2. B two")
    assertEquals(listOf("A", "B") to true, threadPlan(rewritten)!!.let { it.steps.map { step -> step.text } to it.ticked })
    // Written after the first draft and before the second came, it is older than the second.
    val between = listOf(user(1), steps(1, "A" to false, at = 1_500)) + review(1, chosen = "keep-planning", resolved = true) + review(2, "1. B one\n2. B two")
    assertEquals(listOf("B one", "B two") to false, threadPlan(between)!!.let { it.steps.map { step -> step.text } to it.ticked })
    // A draft that does not say when it came has no list from before it.
    val untimed = listOf(user(1), steps(1, "One" to true, at = 5_000)) + review(1, replayText, at = null)
    assertEquals(fromText, threadPlan(untimed)!!.let { it.steps.map { step -> step.text } to it.ticked })
    // A list of an earlier turn is older than the draft: the draft's own text is read.
    val older = listOf(user(1), steps(1, "Old" to true), user(2)) + review(2, "- [ ] First\n- Second\n  more of it\n\n  * nested\n3) Third")
    assertEquals(listOf("First", "Second", "Third") to false, threadPlan(older)!!.let { it.steps.map { step -> step.text } to it.ticked })
    // A list sent before a draft that was sent back, in the same turn, is not the next draft's: that one's own text is read.
    val again = listOf(user(1), steps(1, "A" to false)) + review(1, chosen = "keep-planning", resolved = true) + review(2, "1. B one\n2. B two")
    assertEquals(listOf("B one", "B two") to false, threadPlan(again)!!.let { it.steps.map { step -> step.text } to it.ticked })
    // A draft that was sent back, then a new one: the new one is the plan, as draft 2.
    val second = listOf(user(1)) + review(1, chosen = "keep-planning", resolved = true) + user(2) + review(2)
    assertEquals(2 to "review-2", threadPlan(second)!!.let { it.draft!!.number to it.review?.key })
    // Only a draft that was sent back or dismissed, and no steps: no plan.
    assertNull(threadPlan(listOf(user(1)) + review(1, chosen = "keep-planning", resolved = true)))
    // A text with no list has no steps.
    assertEquals(emptyList<PlanEntry>(), threadPlan(listOf(user(1)) + review(1, "I will just do it."))!!.steps)
  }

  @Test
  fun `a step list is a plan outside Plan mode too, without a draft, and nothing is no plan`() {
    val plan = threadPlan(listOf(user(1), steps(1, "Read" to true, "Write" to false), user(2), steps(2, "Read" to true, "Write" to true, "Test" to false)))!!
    assertNull(plan.draft)
    assertNull(plan.title)
    assertNull(plan.review)
    assertEquals(listOf(true, true, false) to true, plan.steps.map { it.done } to plan.ticked)
    assertNull(threadPlan(listOf(user(1))))
    assertNull(threadPlan(emptyList()))
    assertNull(threadPlan(listOf(user(1), steps(1))))
  }

  @Test
  fun `the title of a plan is its first line when that is a heading, without the marks and a leading Plan`() {
    assertEquals("links that expire" to "1. Add `expires_at` in migration `0042`\n2. Check the expiry in `ShareLink.resolve`\n3. Test both sides of the **7-day** edge\n\nNothing is changed until you accept.", planTitle(replayText))
    assertEquals("Drop files onto the composer" to "1. One", planTitle("# Drop files onto the composer\n1. One"))
    assertEquals("Plan" to "1. One", planTitle("## Plan\n\n\n1. One"))
    assertEquals("The plan: two parts" to "", planTitle("\n### The plan: two parts"))
    // No heading: no title, and the whole text.
    assertEquals(null to "1. One\n2. Two", planTitle("1. One\n2. Two"))
    assertEquals(null to "First do this.\n## Later", planTitle("First do this.\n## Later"))
    assertEquals(null to "#hashtag is no heading", planTitle("#hashtag is no heading"))
    // Marks that close a heading stand apart from its words: a `#` at the end of a word is the word's.
    assertEquals("Migrate to C#" to "", planTitle("## Plan: Migrate to C#"))
    assertEquals("Migrate" to "", planTitle("## Migrate ##"))
    assertEquals(null to "", planTitle(""))
  }

  @Test
  fun `the chip and the header say the draft and how many steps are done`() {
    assertEquals("Plan · draft 1", planChip(1))
    assertEquals("Plan · draft 12", planChip(12))
    assertEquals("Plan", planChip(null))
    val draft = PlanDraft(1, "review-1", "", DraftState.OPEN, null, null)
    fun entries(done: Int, all: Int) = (1..all).map { PlanEntry("step $it", it <= done) }
    assertEquals("draft 1 · 0 of 4", planHeader(ThreadPlan(draft, null, entries(0, 4), false, null)))
    assertEquals("2 of 5", planHeader(ThreadPlan(null, null, entries(2, 5), true, null)))
    assertEquals("draft 2", planHeader(ThreadPlan(draft.copy(number = 2), null, emptyList(), false, null)))
  }

  @Test
  fun `the paragraph that closes a plan after its list is drawn apart, and nothing else is`() {
    val list = "1. Add a handler.\n2. Send both through `attach()`.\n   over two lines\n3. Tests."
    assertEquals(PlanBody(list, "Touches 2 files, adds 1 test file. No new dependencies."), planBody("$list\n\nTouches 2 files, adds 1 test file. No new dependencies."))
    assertEquals(PlanBody("Intro.\n\n- a\n- b", "Two lines\nof one paragraph."), planBody("Intro.\n\n- a\n- b\n\nTwo lines\nof one paragraph.\n"))
    // No list before it, a list at the end, one block only: the body is drawn as it is.
    for (whole in listOf(list, "Only a paragraph.", "First.\n\nSecond.", "$list\n\n- another list", "$list\n\n## A heading", "$list\n\n> a quote", "$list\n\n| a | b |\n|---|---|", "$list\n\n    indented code", "")) {
      assertEquals(PlanBody(whole.trimEnd(), null), planBody(whole), whole)
    }
    // What goes on an item of the list after an empty line is the item's, and a plan with links defined apart is one document: both are drawn whole.
    for (whole in listOf("- First step\n\n  More detail", "- Read [guide][g]\n\n[g]: https://example.com", "- Read [guide][g]\n\nSee it.\n\n[g]: https://example.com", "[g]: https://example.com\n\n- Read [guide][g]\n\nSee it.")) {
      assertEquals(PlanBody(whole, null), planBody(whole), whole)
    }
    // A fence that is open, or that the last block is part of, is code: nothing is taken out of it.
    assertEquals(PlanBody("$list\n\n```\ncode\n\nmore code\n```", null), planBody("$list\n\n```\ncode\n\nmore code\n```"))
    assertEquals(PlanBody("$list\n\n```\ncode\n\nstill code", null), planBody("$list\n\n```\ncode\n\nstill code"))
  }

  @Test
  fun `each row of the history says the draft, when it came, what became of it, and the file of an approved one`() {
    val zone = java.time.ZoneId.of("Europe/Berlin")
    fun at(hour: Int, minute: Int) = java.time.ZonedDateTime.of(2026, 11, 28, hour, minute, 30, 0, zone).toInstant().toEpochMilli()
    assertEquals("draft 2 · 14:02 · open", historyRow(PlanDraft(2, "k", "text", DraftState.OPEN, at(14, 2), null), zone))
    assertEquals("draft 1 · 13:40 · sent back", historyRow(PlanDraft(1, "k", "text", DraftState.SENT_BACK, at(13, 40), null), zone))
    assertEquals("draft 1 · 13:12 · approved · docs/plans/2026-11-28-links.md", historyRow(PlanDraft(1, "k", "text", DraftState.APPROVED, at(13, 12), "docs/plans/2026-11-28-links.md"), zone))
    assertEquals("draft 3 · 09:05 · dismissed", historyRow(PlanDraft(3, "k", "text", DraftState.DISMISSED, at(9, 5), null), zone))
    // An approved draft that was written nowhere names no file, and a draft with no time has none.
    assertEquals("draft 1 · 13:12 · approved", historyRow(PlanDraft(1, "k", "text", DraftState.APPROVED, at(13, 12), null), zone))
    assertEquals("draft 1 · dismissed", historyRow(PlanDraft(1, "k", "text", DraftState.DISMISSED, null, null), zone))
    // By the clock of the place: the same moment elsewhere.
    assertEquals("draft 2 · 13:02 · open", historyRow(PlanDraft(2, "k", "text", DraftState.OPEN, at(14, 2), null), java.time.ZoneId.of("Europe/London")))
  }

  @Test
  fun `the history lists the newest draft first, and a draft with no file opens under its own name`() {
    val drafts = listOf(PlanDraft(1, "a", "one", DraftState.SENT_BACK, 1, null), PlanDraft(2, "b", "two", DraftState.APPROVED, 2, "docs/plans/x.md"), PlanDraft(1, "c", "three", DraftState.OPEN, 3, null))
    assertEquals(listOf("c", "b", "a"), planHistory(drafts).map { it.key })
    assertEquals("Plan · draft 1.md", draftTabName(drafts[0]))
    assertEquals("Plan · draft 2.md", draftTabName(drafts[1]))
  }

  @Test
  fun `a draft says the file its approved review was written to, and no other draft says one`() {
    val text = "## Plan: links that expire\n\n1. One"
    fun review(key: String, chosen: String?, saved: String?) = listOf(
      TranscriptItem.ToolCall("tool-$key", "Ready to code?", "switch_mode", j3.agents.ToolStatus.PENDING, output = text),
      TranscriptItem.Permission(key, "tool-$key", "Ready to code?", listOf(j3.agents.PermissionChoice("yes", "Yes", allows = true, once = true), j3.agents.PermissionChoice("no", "No", allows = false, once = true)),
                                chosen, resolved = chosen != null, kind = "switch_mode", savedAs = saved),
    )
    val drafts = planDrafts(review("r1", "no", "docs/plans/never.md") + review("r2", "yes", "docs/plans/2026-11-28-links-that-expire.md") + review("r3", null, null))
    assertEquals(listOf(null, "docs/plans/2026-11-28-links-that-expire.md", null), drafts.map { it.savedAs })
    assertEquals("docs/plans/2026-11-28-links-that-expire.md", threadPlan(review("r2", "yes", "docs/plans/2026-11-28-links-that-expire.md"))?.draft?.savedAs)
  }
}
