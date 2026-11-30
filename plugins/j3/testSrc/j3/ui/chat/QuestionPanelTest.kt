package j3.ui.chat

import j3.agents.QuestionField
import j3.agents.QuestionOption
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class QuestionPanelTest {
  private val library = QuestionField(
    "q0", "Which date library?",
    options = listOf(QuestionOption("instant", "java.time.Instant", "In the standard library"), QuestionOption("joda", "Joda-Time")),
    freeText = true, required = true, freeTextId = "q0_custom",
  )
  private val targets = QuestionField(
    "q1", "Which targets?", options = listOf(QuestionOption("jvm", "JVM"), QuestionOption("js", "JavaScript"), QuestionOption("native", "Native")), multiple = true,
  )
  private val name = QuestionField("q2", "What is it called?", freeText = true, required = true)
  private val all = listOf(library, targets, name)

  // --- pick ---------------------------------------------------------------------------------------------------------

  @Test
  fun `picking in a single choice replaces what was picked`() {
    val draft = QuestionDraft().pick(library, "instant").pick(library, "joda")
    assertEquals(mapOf("q0" to listOf("joda")), draft.choices)
    // The same one again stays picked: a radio button is not taken back by a second press.
    assertEquals(draft, draft.pick(library, "joda"))
  }

  @Test
  fun `picking in a multiple choice toggles, in the order the agent listed the options`() {
    val draft = QuestionDraft().pick(targets, "native").pick(targets, "jvm")
    assertEquals(mapOf("q1" to listOf("jvm", "native")), draft.choices)
    assertEquals(mapOf("q1" to listOf("native")), draft.pick(targets, "jvm").choices)
    assertEquals(emptyMap<String, List<String>>(), draft.pick(targets, "jvm").pick(targets, "native").choices)
  }

  @Test
  fun `only what the agent offered can be picked`() {
    assertEquals(QuestionDraft(), QuestionDraft().pick(library, "moment.js"))
    assertEquals(QuestionDraft(), QuestionDraft().pick(name, "anything"))
  }

  @Test
  fun `a number key picks the option at that place`() {
    assertEquals("instant", optionForKey(library, 1))
    assertEquals("native", optionForKey(targets, 3))
    assertEquals(null, optionForKey(library, 3))
    assertEquals(null, optionForKey(library, 0))
    assertEquals(null, optionForKey(name, 1))
  }

  // --- canSubmit ----------------------------------------------------------------------------------------------------

  @Test
  fun `nothing chosen for a required question keeps Submit off`() {
    assertFalse(canSubmit(all, QuestionDraft()))
    // The question that is not required does not help.
    assertFalse(canSubmit(all, QuestionDraft().pick(targets, "jvm")))
    assertFalse(canSubmit(all, QuestionDraft().pick(library, "joda")))
    // Blank text is not an answer.
    assertFalse(canSubmit(all, QuestionDraft(texts = mapOf("q0" to "  ", "q2" to "\n"))))
  }

  @Test
  fun `every required question needs a choice or text`() {
    assertTrue(canSubmit(all, QuestionDraft(texts = mapOf("q2" to "Expiry")).pick(library, "joda")))
    assertTrue(canSubmit(all, QuestionDraft(texts = mapOf("q0" to "the old one", "q2" to "Expiry"))))
    assertTrue(canSubmit(listOf(targets), QuestionDraft()))
    assertTrue(canSubmit(emptyList(), QuestionDraft()))
  }

  @Test
  fun `a choice that is no longer among the options does not count`() {
    assertFalse(canSubmit(listOf(library), QuestionDraft(choices = mapOf("q0" to listOf("moment.js")))))
  }

  // --- answersOf ----------------------------------------------------------------------------------------------------

  @Test
  fun `answers hold choices by question and words by the field the agent has for them`() {
    val draft = QuestionDraft(texts = mapOf("q0" to " but the newest ", "q2" to "Expiry")).pick(library, "instant").pick(targets, "js").pick(targets, "jvm")
    assertEquals(
      mapOf("q0" to listOf("instant"), "q0_custom" to listOf("but the newest"), "q1" to listOf("jvm", "js"), "q2" to listOf("Expiry")),
      answersOf(all, draft),
    )
  }

  @Test
  fun `what was not answered is left out`() {
    assertEquals(mapOf("q2" to listOf("x")), answersOf(all, QuestionDraft(texts = mapOf("q0" to " ", "q2" to "x", "stranger" to "y"), choices = mapOf("q1" to emptyList(), "ghost" to listOf("z")))))
    assertEquals(emptyMap<String, List<String>>(), answersOf(all, QuestionDraft()))
  }

  // --- answeredLine -------------------------------------------------------------------------------------------------

  @Test
  fun `an answered question is one line with the labels of what was chosen`() {
    assertEquals("Which date library? → java.time.Instant", answeredLine(library, mapOf("q0" to listOf("instant"))))
    assertEquals("Which targets? → JVM, Native", answeredLine(targets, mapOf("q1" to listOf("jvm", "native"))))
    assertEquals("What is it called? → Expiry", answeredLine(name, mapOf("q2" to listOf("Expiry"))))
  }

  @Test
  fun `words of the user's own are part of the line`() {
    assertEquals("Which date library? → the old one", answeredLine(library, mapOf("q0_custom" to listOf("the old one"))))
    assertEquals("Which date library? → Joda-Time, but pinned", answeredLine(library, mapOf("q0" to listOf("joda"), "q0_custom" to listOf("but pinned"))))
  }

  @Test
  fun `a question without an answer says so`() {
    assertEquals("Which targets? → (no answer)", answeredLine(targets, mapOf("q0" to listOf("instant"))))
    assertEquals("Which targets? → (no answer)", answeredLine(targets, null))
    assertEquals("Which targets? → (no answer)", answeredLine(targets, mapOf("q1" to emptyList())))
  }

  @Test
  fun `an answer in several lines stays on one line`() {
    assertEquals("What is it called? → Expiry of links", answeredLine(name, mapOf("q2" to listOf("Expiry\n  of links"))))
  }

  // --- what the conversation and the panel show ---------------------------------------------------------------------

  private fun question(resolved: Boolean = false, dismissed: Boolean = false, answers: Map<String, List<String>>? = null) =
    TranscriptItem.Question("question-1", "Please answer the following questions.", listOf(library, targets), answers, resolved, dismissed)

  @Test
  fun `an answered question is drawn as one line per question`() {
    assertEquals(
      listOf("Which date library? → Joda-Time", "Which targets? → (no answer)"),
      questionLines(question(resolved = true, answers = mapOf("q0" to listOf("joda"))), turnRunning = true),
    )
  }

  @Test
  fun `a dismissed question says so, and so does one left open by a turn that is over`() {
    assertEquals(listOf("Please answer the following questions. → Dismissed"), questionLines(question(resolved = true, dismissed = true), turnRunning = true))
    assertEquals(listOf("Please answer the following questions. → Dismissed"), questionLines(question(), turnRunning = false))
  }

  @Test
  fun `an open question of the running turn is a pointer to the panel`() {
    assertEquals(listOf("Please answer the following questions. → waiting for your answer"), questionLines(question(), turnRunning = true))
  }

  @Test
  fun `a form without fields that was accepted says so`() {
    val empty = TranscriptItem.Question("question-2", "Go on?", emptyList(), emptyMap(), resolved = true)
    assertEquals(listOf("Go on? → Answered"), questionLines(empty, turnRunning = false))
  }

  @Test
  fun `the panel shows the open question of the running turn only`() {
    val open = question()
    val items = listOf(TranscriptItem.UserMessage("t1-u", "go"), question(resolved = true, dismissed = true).copy(key = "question-0"), open)
    assertEquals(open, openQuestion(items, turnRunning = true))
    assertEquals(null, openQuestion(items, turnRunning = false))
    assertEquals(null, openQuestion(items.dropLast(1), turnRunning = true))
  }

  @Test
  fun `the time the agent still waits is counted down`() {
    assertEquals("Codex will go on without an answer in 0:42", autoAnswerLine("Codex", autoAnswerAt = 100_000, now = 58_000))
    assertEquals("Codex will go on without an answer in 0:01", autoAnswerLine("Codex", autoAnswerAt = 100_000, now = 99_500))
    assertEquals("Codex will go on without an answer in 0:00", autoAnswerLine("Codex", autoAnswerAt = 100_000, now = 160_000))
    assertEquals(null, autoAnswerLine("Codex", autoAnswerAt = null, now = 0))
  }

  @Test
  fun `a question left open by an earlier turn does not come back when a later turn runs`() {
    val stale = question().copy(key = "question-old")
    val before = listOf(TranscriptItem.UserMessage("t1-u", "go"), stale, TranscriptItem.UserMessage("t2-u", "again"))
    assertEquals(null, openQuestion(before, turnRunning = true))
    assertFalse(inRunningTurn(before, stale.key, turnRunning = true))
    // A newer question of the running turn is the one shown, not the stale one before it.
    val fresh = question()
    val items = before + fresh
    assertEquals(fresh, openQuestion(items, turnRunning = true))
    assertTrue(inRunningTurn(items, fresh.key, turnRunning = true))
    assertFalse(inRunningTurn(items, fresh.key, turnRunning = false))
    // A message steered into the turn does not start a new one.
    val steered = items + TranscriptItem.UserMessage("t2-s1", "also this", steer = true)
    assertEquals(fresh, openQuestion(steered, turnRunning = true))
    assertEquals(listOf("Please answer the following questions. → Dismissed"), questionLines(stale, inRunningTurn(steered, stale.key, turnRunning = true)))
  }

  @Test
  fun `the lines of a question in the conversation show what the agent wrote without its marks, and what the user typed as typed`() {
    val field = j3.agents.QuestionField("q", "Which **date** library?", null, listOf(j3.agents.QuestionOption("a", "`java.time` *recommended*")), freeTextId = "q-text")
    assertEquals("Which date library? → java.time recommended, my **own** words", answeredLine(field, mapOf("q" to listOf("a"), "q-text" to listOf("my **own** words"))))
    val open = TranscriptItem.Question("k", "## Please answer", listOf(field))
    assertEquals(listOf("Please answer → waiting for your answer"), questionLines(open, turnRunning = true))
    assertEquals(listOf("Please answer → Dismissed"), questionLines(open, turnRunning = false))
  }

  // --- the card of board `Plan` ---------------------------------------------------------------------------------------

  @Test
  fun `the chip counts the questions from one`() {
    assertEquals("Question 1 of 1", questionChip(1, 1))
    assertEquals("Question 2 of 3", questionChip(2, 3))
  }

  @Test
  fun `in Plan mode a question is answered to build or to keep planning, and elsewhere there is one Answer`() {
    val plan = j3.permissions.PermissionMode.PLAN
    val hint = "Send the answer and leave Plan mode: the agent goes on in "
    // With the mode the thread had before planning, and Supervised when none is known.
    assertEquals(AnswerButtons("Answer and build", hint + "Auto-accept edits", "Answer, keep planning", ownWords = true), answerButtons(plan, j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS, library, 1))
    assertEquals(AnswerButtons("Answer and build", hint + "Supervised", "Answer, keep planning", ownWords = true), answerButtons(plan, null, library, 1))
    assertEquals(hint + "Supervised", answerButtons(plan, plan, library, 1).buildHint)
    // Not in Plan mode: no build button, and `Answer` in place of `Submit`.
    assertEquals(AnswerButtons(null, null, "Answer", ownWords = true), answerButtons(j3.permissions.PermissionMode.SUPERVISED, null, library, 1))
    assertEquals(AnswerButtons(null, null, "Answer", ownWords = true), answerButtons(j3.permissions.PermissionMode.FULL_ACCESS, plan, name, 1))
    // The message box answers only a form of one question that takes free text.
    assertFalse(answerButtons(plan, null, targets, 1).ownWords)
    assertFalse(answerButtons(plan, null, library, 3).ownWords)
    assertFalse(answerButtons(plan, null, null, 0).ownWords)
    // Options and free text, but no field of the agent for the user's own words: the box has nowhere to put them.
    assertFalse(answerButtons(plan, null, library.copy(freeTextId = null), 1).ownWords)
  }

  @Test
  fun `what is typed in the message box answers the one question, in the field the agent has for own words`() {
    assertEquals("Change the plan, or answer in your own words…", ownWordsPlaceholder(plan = true))
    assertEquals("Answer in your own words…", ownWordsPlaceholder(plan = false))
    assertEquals(mapOf("q0_custom" to listOf("neither: use the clock of the server")), ownWordsAnswer(library, "  neither: use the clock of the server \n"))
    assertEquals(mapOf("q2" to listOf("Paste")), ownWordsAnswer(name, "Paste"))
    assertEquals(null, ownWordsAnswer(library, "  "))
    assertEquals(null, ownWordsAnswer(targets, "all of them"))
    assertEquals(null, ownWordsAnswer(library.copy(freeTextId = null), "words"))
  }

  @Test
  fun `the line beside the chip is the question itself, and nothing the agent wrote is left out`() {
    // As Claude's adapter sends one: a short name, and the question as what the field is about and as the message.
    val folder = QuestionField("question_0", "Folder", "What should happen when someone drops a folder?", options = library.options)
    assertEquals(QuestionHead("What should happen when someone drops a folder?", "Folder", emptyList()), questionHead("What should happen when someone drops a folder?", folder))
    // A form of several: the words over the whole form stay, under the line.
    assertEquals(QuestionHead("What should happen when someone drops a folder?", "Folder", listOf("Please answer the following questions.")), questionHead("Please answer the following questions.", folder))
    // A field with a name only: that is the question. The agent's own words are said once.
    assertEquals(QuestionHead("Which date library?", null, emptyList()), questionHead("Which date library?", library))
    assertEquals(QuestionHead("Which date library?", null, listOf("Pick **one**.")), questionHead("Pick **one**.", library))
    // No field at all: the agent's words. Marks are taken off the one line, so the words with their marks stay under it.
    assertEquals(QuestionHead("Go on with the plan?", null, emptyList()), questionHead("Go on with the plan?", null))
    // A question of more than one line is shown whole under its first line, once: no warning is lost.
    val warned = "Which migration?\nDo not delete existing rows."
    assertEquals(QuestionHead("Which migration?", null, listOf(warned)), questionHead(warned, library.copy(title = warned)))
    assertEquals(QuestionHead("Which migration?", "Migration", listOf(warned)), questionHead(warned, library.copy(title = "Migration", description = warned)))
    // An option's second line is one plain line only when it is one line.
    assertTrue(oneLine("Simplest. The plan as written."))
    assertFalse(oneLine("Fast migration\n**Deletes existing data.**"))
    assertTrue(oneLine("\n one \n"))
  }

  @Test
  fun `the message box answers a question only when nothing else would go with the message`() {
    fun box(text: String = "use the clock", attachments: Int = 0, comments: Int = 0, selection: Boolean = false, pasting: Boolean = false, steer: Boolean = false) =
      boxAnswers(library, 1, j3.permissions.PermissionMode.PLAN, text, attachments, comments, selection, pasting, steer)
    assertEquals(mapOf("q0_custom" to listOf("use the clock")), box())
    // A file, a review comment, lines of a file, a paste that is still made, a steer: that is a message, and it goes its own way.
    assertEquals(null, box(attachments = 1))
    assertEquals(null, box(comments = 1))
    assertEquals(null, box(selection = true))
    assertEquals(null, box(pasting = true))
    assertEquals(null, box(steer = true))
    // A command of the agent is no answer.
    assertEquals(null, box(text = "/compact"))
    assertEquals(null, box(text = " "))
    // A form the box cannot answer.
    assertEquals(null, boxAnswers(targets, 1, j3.permissions.PermissionMode.PLAN, "all", 0, 0, false, false, false))
    assertEquals(null, boxAnswers(library, 2, j3.permissions.PermissionMode.PLAN, "all", 0, 0, false, false, false))
  }

  @Test
  fun `the line of an answer that did not go is shown on its own question only`() {
    val refused = j3.sessions.BuildRefused("q-1", j3.sessions.BUILD_REFUSED)
    assertEquals("The agent did not leave Plan mode; nothing was answered", questionProblem("q-1", refused))
    assertEquals(null, questionProblem("q-2", refused))
    assertEquals(null, questionProblem("q-1", null))
  }

  @Test
  fun `an open question that is drawn as a card above the message box has no line in the conversation`() {
    val open = TranscriptItem.Question("k", "Please answer", emptyList())
    assertEquals(emptyList<String>(), questionLines(open, turnRunning = true, asCard = true))
    // Without its card, the line points to it as before; and what is answered or dismissed keeps its line.
    assertEquals(listOf("Please answer → waiting for your answer"), questionLines(open, turnRunning = true, asCard = false))
    assertEquals(listOf("Please answer → Dismissed"), questionLines(open, turnRunning = false, asCard = true))
    assertEquals(listOf("Please answer → Answered"), questionLines(open.copy(resolved = true, answers = emptyMap()), turnRunning = true, asCard = true))
  }
}
