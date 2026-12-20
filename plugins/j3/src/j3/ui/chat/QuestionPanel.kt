package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import j3.agents.QuestionField
import j3.permissions.label
import j3.threads.TranscriptItem
import j3.ui.kit.ButtonKind
import j3.ui.kit.ChatLooks
import j3.ui.kit.ChatPanelSize
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitField
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitPress
import j3.ui.kit.partShown
import j3.ui.kit.rememberRowShown
import kotlinx.coroutines.delay
import org.jetbrains.jewel.ui.component.Text

/**
 * What the user has picked and typed for a question so far. [choices] holds option values by field id, [texts] the
 * user's own words by field id, and [index] is the question in front.
 */
data class QuestionDraft(val choices: Map<String, List<String>> = emptyMap(), val texts: Map<String, String> = emptyMap(), val index: Int = 0)

/** Picks [value] in [field]: a single choice replaces what was picked, a multiple choice toggles. Only an offered option is picked. */
fun QuestionDraft.pick(field: QuestionField, value: String): QuestionDraft {
  if (field.options.none { it.value == value }) return this
  val before = choices[field.id].orEmpty()
  val after = when {
    !field.multiple -> listOf(value)
    // Kept in the order the agent listed the options, whatever order they were pressed in.
    else -> field.options.map { it.value }.filter { if (it == value) it !in before else it in before }
  }
  return copy(choices = if (after.isEmpty()) choices - field.id else choices + (field.id to after))
}

/** The option the number key [digit] picks: key 1 is the first option. Null when there is none at that place. */
fun optionForKey(field: QuestionField, digit: Int): String? = field.options.getOrNull(digit - 1)?.value

private fun picked(field: QuestionField, choices: Map<String, List<String>>): List<String> {
  val chosen = choices[field.id].orEmpty()
  return field.options.map { it.value }.filter { it in chosen }.let { if (field.multiple) it else it.take(1) }
}

private fun words(field: QuestionField, draft: QuestionDraft): String? = if (field.freeText) draft.texts[field.id]?.trim()?.takeIf { it.isNotEmpty() } else null

/** True when every required question has a choice or text. Submit is off until then. */
fun canSubmit(fields: List<QuestionField>, draft: QuestionDraft): Boolean =
  fields.all { !it.required || picked(it, draft.choices).isNotEmpty() || words(it, draft) != null }

/**
 * The draft as the answers the session takes: option values by field id, and the user's own words by
 * [QuestionField.freeTextId], or by the field id for a question without options. What was not answered is left out.
 */
fun answersOf(fields: List<QuestionField>, draft: QuestionDraft): Map<String, List<String>> {
  val answers = LinkedHashMap<String, List<String>>()
  for (field in fields) {
    val picked = picked(field, draft.choices)
    if (picked.isNotEmpty()) answers[field.id] = picked
    val words = words(field, draft) ?: continue
    answers[if (field.options.isEmpty()) field.id else field.freeTextId ?: continue] = listOf(words)
  }
  return answers
}

/** The chip of the question card: `Question 1 of 1`. [number] counts from 1. */
fun questionChip(number: Int, count: Int): String = "Question $number of $count"

const val ANSWER_AND_BUILD = "Answer and build"
const val ANSWER_KEEP_PLANNING = "Answer, keep planning"
const val ANSWER = "Answer"
const val OWN_WORDS_BELOW = "or write your own below"

/** The line for the card of the question [key]: what [refused] says, when it is of this question. */
fun questionProblem(key: String, refused: j3.sessions.BuildRefused?): String? = refused?.takeIf { it.key == key }?.line

/**
 * The buttons that answer a question. In Plan mode: [build], with its tooltip [buildHint], which leaves Plan mode
 * and then answers, and [answer], which answers and keeps planning. In any other mode there is no [build], and
 * [answer] is `Answer`. [ownWords]: the form is one question that takes free text, so the message box answers it.
 */
data class AnswerButtons(val build: String?, val buildHint: String?, val answer: String, val ownWords: Boolean)

/** The buttons for a form of [fields] questions whose question in front is [field], in a thread in [mode] that was in [modeBefore] before it went to Plan. */
fun answerButtons(mode: j3.permissions.PermissionMode, modeBefore: j3.permissions.PermissionMode?, field: QuestionField?, fields: Int): AnswerButtons {
  // The box can answer only where the agent has a place for the user's own words: the field itself, or one beside its options.
  val ownWords = fields == 1 && field != null && field.freeText && (field.options.isEmpty() || field.freeTextId != null)
  if (mode != j3.permissions.PermissionMode.PLAN) return AnswerButtons(null, null, ANSWER, ownWords)
  val after = modeBefore?.takeIf { it != j3.permissions.PermissionMode.PLAN } ?: j3.permissions.PermissionMode.SUPERVISED
  return AnswerButtons(ANSWER_AND_BUILD, "Send the answer and leave Plan mode: the agent goes on in ${after.label}", ANSWER_KEEP_PLANNING, ownWords)
}

/**
 * The head of the question card: the [line] beside the chip, which is the first line of the question itself; the
 * short [label] of its field, when the agent named the field apart from the question; and [more], what the agent
 * wrote that the line does not say in full, as its Markdown, each text once. [line] and [label] are plain.
 */
data class QuestionHead(val line: String, val label: String?, val more: List<String>)

/** Whether [text] is one line of words: then it can stand as one plain line, with nothing left out. */
fun oneLine(text: String): Boolean = text.lineSequence().count { it.isNotBlank() } <= 1

/** The head for the agent's [message] and the question [field] in front. */
fun questionHead(message: String, field: QuestionField?): QuestionHead {
  // The question itself is what the field is about, when the agent says that, and else the name of the field.
  val asked = field?.description?.takeIf { it.isNotBlank() } ?: field?.title?.takeIf { it.isNotBlank() } ?: message
  val line = plainLine(asked)
  val label = field?.title?.takeIf { it !== asked && it.isNotBlank() && oneLine(it) && plainLine(it) != line }?.let { plainLine(it) }
  // Shown whole under the line: every text that the line and the label do not say in full.
  val more = listOfNotNull(message, field?.description, field?.title).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    .filter { text -> !oneLine(text) || (plainLine(text) != line && plainLine(text) != label) }
  return QuestionHead(line, label, more)
}

/**
 * What a press of Send in the message box answers the open question with, for the one [field] of a form of [fields]
 * questions: the user's own words ([ownWordsAnswer]). Null when the box holds more than words for the answer (files,
 * review comments, a selection of a file, a paste that is still made), a command of the agent, a steer, or when the
 * box cannot answer this form: then the press is a message, as it always was.
 */
fun boxAnswers(
  field: QuestionField?, fields: Int, mode: j3.permissions.PermissionMode, text: String, attachments: Int, comments: Int, selection: Boolean, pasting: Boolean, steer: Boolean,
): Map<String, List<String>>? {
  if (field == null || steer || pasting || selection || attachments > 0 || comments > 0 || text.trimStart().startsWith("/")) return null
  if (!answerButtons(mode, null, field, fields).ownWords) return null
  return ownWordsAnswer(field, text)
}

/** What the message box says while it answers a question in the user's own words. */
fun ownWordsPlaceholder(plan: Boolean): String = if (plan) "Change the plan, or answer in your own words…" else "Answer in your own words…"

/**
 * [text], typed in the message box, as the answer to the one question [field] of a form: under the field the agent
 * has for the user's own words. Null when the question has no such field, or nothing was typed.
 */
fun ownWordsAnswer(field: QuestionField, text: String): Map<String, List<String>>? {
  val words = text.trim().takeIf { it.isNotEmpty() && field.freeText } ?: return null
  return mapOf((if (field.options.isEmpty()) field.id else field.freeTextId ?: return null) to listOf(words))
}

/** One quiet line for an answered question: `Which date library? → java.time.Instant`. */
fun answeredLine(field: QuestionField, answers: Map<String, List<String>>?): String {
  val chosen = answers?.get(field.id).orEmpty()
  // One line: what the agent wrote is shown without its marks. What the user typed is shown as typed.
  val parts = if (field.options.isEmpty()) chosen.take(1)
              else field.options.filter { it.value in chosen }.map { plainLine(it.label) } + field.freeTextId?.let { answers?.get(it) }.orEmpty().take(1)
  val said = parts.map { it.trim().replace(Regex("\\s+"), " ") }.filter { it.isNotEmpty() }
  return "${plainLine(field.title)} → ${if (said.isEmpty()) "(no answer)" else said.joinToString(", ")}"
}

/**
 * A question as the conversation shows it. Answered: one line per question. Without an answer: one line that says
 * so, and none while the question is drawn as a card above the message box ([asCard]).
 * A question left open by a turn that is over can no longer be answered, and reads as dismissed.
 */
fun questionLines(item: TranscriptItem.Question, turnRunning: Boolean, asCard: Boolean = false): List<String> = when {
  item.dismissed || (!item.resolved && !turnRunning) -> listOf("${plainLine(item.message)} → Dismissed")
  // The card of the question stands right under the conversation: a line that points to it says nothing.
  !item.resolved && asCard -> emptyList()
  !item.resolved -> listOf("${plainLine(item.message)} → waiting for your answer")
  item.fields.isEmpty() -> listOf("${plainLine(item.message)} → Answered")
  else -> item.fields.map { answeredLine(it, item.answers) }
}

/** Where the newest turn starts: after the last message that started one. A steered message starts none. */
internal fun newestTurn(items: List<TranscriptItem>): List<TranscriptItem> =
  items.drop(items.indexOfLast { startsTurn(it) } + 1)

/** True when the item with [key] belongs to the turn that runs now. Only such a question can still be answered. */
fun inRunningTurn(items: List<TranscriptItem>, key: String, turnRunning: Boolean): Boolean =
  turnRunning && newestTurn(items).any { it.key == key }

/**
 * The question the panel above the composer shows: the first open one of the turn that runs now. A question left
 * open by an earlier turn (the app was closed on it) is never shown again: nobody waits for its answer.
 */
fun openQuestion(items: List<TranscriptItem>, turnRunning: Boolean): TranscriptItem.Question? =
  if (!turnRunning) null else newestTurn(items).firstOrNull { it is TranscriptItem.Question && !it.resolved } as? TranscriptItem.Question

/** `Codex will go on without an answer in 0:42`, for an agent that answers its own question after a time. */
fun autoAnswerLine(agentName: String, autoAnswerAt: Long?, now: Long): String? {
  if (autoAnswerAt == null) return null
  return "$agentName will go on without an answer in ${clock((autoAnswerAt - now + 999).coerceAtLeast(0) / 1000)}"
}

private val DIGITS = listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine)

/** The main answer is the only primary button in the question card. */
@Composable
private fun AnswerButton(text: String, main: Boolean, enabled: Boolean = true, tip: String? = null, onClick: () -> Unit) {
  val button = @Composable {
    KitButton(text, onClick, kind = if (main) ButtonKind.Primary else ButtonKind.Default, enabled = enabled)
  }
  if (tip == null) button() else KitTooltip(tip) { button() }
}

/**
 * The agent's open question, above the composer, as the board `Plan` draws its card: the chip `Question 1 of 1` and
 * the question in one line; the options, each with its mark, its label and its second line, the chosen one in the
 * accent; and the row of buttons. In Plan mode ([mode]) the question is answered to build ([onBuild], which leaves
 * Plan mode first) or to keep planning; elsewhere there is one `Answer`. A form of one question that takes free text
 * is also answered from the message box under the card. Only [onAnswer] with answers, and [onBuild], answer it.
 * Null answers dismiss it. Number keys still pick an option; the digits are not drawn.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuestionPanel(
  question: TranscriptItem.Question, agentName: String, answerable: Boolean,
  mode: j3.permissions.PermissionMode = j3.permissions.PermissionMode.SUPERVISED, modeBefore: j3.permissions.PermissionMode? = null,
  onBuild: (Map<String, List<String>>) -> Unit = {},
  /** For a picture: the option that is shown as chosen from the start. */
  chosenFirst: String? = null,
  /** Why the last press of a button here did not answer the question ([questionProblem]): a line under the buttons. */
  notAnswered: String? = null,
  onAnswer: (Map<String, List<String>>?) -> Unit,
) {
  val colors = Kit.colors
  val dim = Kit.colors.inkMuted
  val fields = question.fields
  var draft by remember(question.key) { mutableStateOf(fields.firstOrNull()?.let { first -> chosenFirst?.let { QuestionDraft().pick(first, it) } } ?: QuestionDraft()) }
  val index = draft.index.coerceIn(0, (fields.size - 1).coerceAtLeast(0))
  val field = fields.getOrNull(index)
  val last = index >= fields.size - 1
  val buttons = answerButtons(mode, modeBefore, field, fields.size)
  var typing by remember(question.key) { mutableStateOf(false) }
  val focus = remember(question.key) { FocusRequester() }
  // The panel takes the keyboard when it appears, so the number keys pick at once.
  LaunchedEffect(question.key) { runCatching { focus.requestFocus() } }
  var now by remember { mutableStateOf(System.currentTimeMillis()) }
  LaunchedEffect(question.autoAnswerAt) {
    while (question.autoAnswerAt != null) {
      now = System.currentTimeMillis()
      delay(1000)
    }
  }
  val shape = RoundedCornerShape(KitRadius.dp.card)
  Column(
    Modifier.fillMaxWidth().border(KitSpace.stroke, colors.border, shape)
      // Before the focus target, so that it also gets the keys pressed while the panel itself has the focus.
      .onKeyEvent { event ->
        // Number keys pick an option. Not while the user types an answer: there a digit is a digit.
        if (!answerable || typing || field == null || event.type != KeyEventType.KeyDown || event.isCtrlPressed || event.isMetaPressed || event.isAltPressed) return@onKeyEvent false
        val value = optionForKey(field, DIGITS.indexOf(event.key) + 1) ?: return@onKeyEvent false
        draft = draft.pick(field, value)
        focus.requestFocus()
        true
      }
      .focusRequester(focus).focusable()
      .padding(horizontal = S.s4, vertical = S.s3),
    verticalArrangement = Arrangement.spacedBy(S.s2),
  ) {
    val head = questionHead(question.message, field)
    Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
      Text(questionChip(index + 1, fields.size.coerceAtLeast(1)), style = Kit.type.bodyStrong, modifier = Modifier.weight(1f))
      if (answerable) IconBox("Dismiss without answering", onClick = { onAnswer(null) }) { crossGlyph(it) }
    }
    Text(head.line, style = Kit.type.chat)
    head.label?.let { Text(it, color = dim, style = Kit.type.secondary) }
    // What the agent wrote that the line does not say in full, as markdown, as its messages are.
    for (text in head.more) key(text) { MarkdownMessage(text) }
    if (field != null) {
      val chosen = draft.choices[field.id].orEmpty()
      if (field.options.isNotEmpty()) Column(Modifier.heightIn(max = ChatPanelSize.choicesHeight).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
        for (option in field.options) {
          val on = option.value in chosen
          QuestionChoice(on, field.multiple, answerable, { draft = draft.pick(field, option.value) }) {
            // One line: the label without its marks. Its second line is dim and smaller, also without marks.
            // A label or a second line of several lines is shown whole, as markdown: nothing the agent wrote about a choice is cut.
            if (oneLine(option.label)) Text(plainLine(option.label), style = Kit.type.body, color = colors.ink) else MarkdownMessage(option.label)
            option.description?.takeIf { it.isNotBlank() }?.let { if (oneLine(it)) Text(plainLine(it), color = if (on) colors.inkOnSelectionMuted else dim, style = Kit.type.secondary) else MarkdownMessage(it) }
          }
        }
      }
      // A form whose answer the message box does not take keeps a field of its own for the user's words.
      if (field.freeText && !buttons.ownWords) {
        // The draft keeps the answer while the user moves between questions.
        key(question.key, field.id) {
          val label = "Or answer in your own words"
          if (field.options.isNotEmpty()) Text(label, color = dim, style = Kit.type.secondary)
          KitField(
            draft.texts[field.id].orEmpty(), { draft = draft.copy(texts = draft.texts + (field.id to it)) },
            Modifier.fillMaxWidth().onFocusChanged { typing = it.hasFocus }, said = label, enabled = answerable,
          )
        }
      }
    }
    autoAnswerLine(agentName, question.autoAnswerAt, now)?.let { Text(it, style = Kit.type.secondary, color = colors.warning) }
    // While the thread could not be read the question is only shown: the one that waits may be another.
    if (answerable) FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
      val ready = canSubmit(fields, draft)
      if (last) {
        if (buttons.build != null) AnswerButton(buttons.build, main = true, enabled = ready, tip = buttons.buildHint) { onBuild(answersOf(fields, draft)) }
        AnswerButton(buttons.answer, main = buttons.build == null, enabled = ready, tip = if (buttons.build != null) "Send the answer and keep planning" else null) { onAnswer(answersOf(fields, draft)) }
      }
      else AnswerButton("Next question", main = true) { draft = draft.copy(index = index + 1) }
      if (index > 0) AnswerButton("Previous", main = false) { draft = draft.copy(index = index - 1) }
      if (last && buttons.ownWords) Text(OWN_WORDS_BELOW, color = dim, style = Kit.type.secondary, modifier = Modifier.align(Alignment.CenterVertically))
    }
    notAnswered?.let { Text(it, color = colors.warning, style = Kit.type.secondary) }
    if (last && !canSubmit(fields, draft)) Text("Every question marked as required needs an answer first.", style = Kit.type.secondary, color = dim)
  }
}

/** Native questions and saved decisions use the same keyboard and pointer controls. */
@Composable
internal fun QuestionChoice(on: Boolean, multiple: Boolean, enabled: Boolean, pick: () -> Unit, label: @Composable () -> Unit) {
  val colors = Kit.colors
  val row = RoundedCornerShape(KitRadius.dp.control)
  val choice = rememberRowShown()
  val shown = choice.partShown()
  val hovered = enabled && (shown.hovered || shown.pressed)
  val background = when {
    on -> colors.selection
    hovered -> colors.surfaceControl
    else -> Color.Transparent
  }
  val marker = if (multiple) RoundedCornerShape(KitRadius.dp.control) else CircleShape
  val outline = if (hovered || shown.ring) colors.accentText else colors.inkMuted
  Row(
    Modifier.fillMaxWidth().kitFocusRing(shown.ring, row).clip(row)
      .background(background)
      .semantics { if (!multiple) selected = on }
      .kitPress(choice, null, if (multiple) Role.Checkbox else Role.RadioButton, enabled, onClick = pick, toggled = on.takeIf { multiple })
      .padding(horizontal = S.s2, vertical = S.s1),
    horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.Top,
  ) {
    Box(
      Modifier.size(Kit.size.icon.dp)
        .then(if (on) Modifier.background(colors.accent, marker) else Modifier.border(ChatLooks.choiceStroke, outline, marker)),
      contentAlignment = Alignment.Center,
    ) {
      if (on) Canvas(Modifier.fillMaxSize()) {
        if (multiple) checkGlyph(colors.inkOnAccent)
        else drawCircle(colors.inkOnAccent, radius = size.minDimension * 0.22f)
      }
    }
    Column(Modifier.weight(1f)) { label() }
  }
}
