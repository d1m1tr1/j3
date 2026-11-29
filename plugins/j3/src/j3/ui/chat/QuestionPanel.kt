package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import j3.agents.QuestionField
import j3.threads.TranscriptItem
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField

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
 * A question as the conversation shows it. Answered: one line per question. Without an answer: one line that says so.
 * A question left open by a turn that is over can no longer be answered, and reads as dismissed.
 */
fun questionLines(item: TranscriptItem.Question, turnRunning: Boolean): List<String> = when {
  item.dismissed || (!item.resolved && !turnRunning) -> listOf("${plainLine(item.message)} → Dismissed")
  !item.resolved -> listOf("${plainLine(item.message)} → waiting for your answer")
  item.fields.isEmpty() -> listOf("${plainLine(item.message)} → Answered")
  else -> item.fields.map { answeredLine(it, item.answers) }
}

/** Where the newest turn starts: after the last message that started one. A steered message starts none. */
private fun newestTurn(items: List<TranscriptItem>): List<TranscriptItem> =
  items.drop(items.indexOfLast { it is TranscriptItem.UserMessage && !it.steer } + 1)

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

/**
 * The agent's open question, above the composer: one question at a time, its options, a field for the user's own
 * words, and the way out without an answer. Only [onAnswer] with answers answers it. Null answers dismiss it.
 */
@Composable
fun QuestionPanel(question: TranscriptItem.Question, agentName: String, answerable: Boolean, onAnswer: (Map<String, List<String>>?) -> Unit) {
  val colors = JewelTheme.globalColors
  val amber = j3.ui.statusColor(j3.ui.ThreadStatus.QUESTION)
  var draft by remember(question.key) { mutableStateOf(QuestionDraft()) }
  val fields = question.fields
  val index = draft.index.coerceIn(0, (fields.size - 1).coerceAtLeast(0))
  val field = fields.getOrNull(index)
  val last = index >= fields.size - 1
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
  Column(
    Modifier.fillMaxWidth().background(amber.copy(alpha = 0.07f), RoundedCornerShape(10.dp)).border(1.dp, amber.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
      // Before the focus target, so that it also gets the keys pressed while the panel itself has the focus.
      .onKeyEvent { event ->
        // Number keys pick an option. Not while the user types an answer: there a digit is a digit.
        if (typing || field == null || event.type != KeyEventType.KeyDown || event.isCtrlPressed || event.isMetaPressed || event.isAltPressed) return@onKeyEvent false
        val value = optionForKey(field, DIGITS.indexOf(event.key) + 1) ?: return@onKeyEvent false
        draft = draft.pick(field, value)
        true
      }
      .focusRequester(focus).focusable()
      .padding(12.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      // The agent's own words: drawn as markdown, as its messages are.
      MarkdownMessage(question.message, Modifier.weight(1f))
      if (fields.size > 1) Text("${index + 1} of ${fields.size}", color = colors.text.info)
    }
    if (field != null) {
      if (field.title != question.message) MarkdownMessage(field.title)
      field.description?.takeIf { it != question.message }?.let { MarkdownMessage(it) }
      val chosen = draft.choices[field.id].orEmpty()
      Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        field.options.forEachIndexed { place, option ->
          val on = option.value in chosen
          Row(
            Modifier.fillMaxWidth().border(1.dp, if (on) colors.outlines.focused else colors.borders.normal, RoundedCornerShape(6.dp))
              .clickable { draft = draft.pick(field, option.value) }.padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            // A round mark for one answer, a square one for several.
            Text(if (field.multiple) (if (on) "☑" else "☐") else (if (on) "◉" else "○"), color = if (on) colors.outlines.focused else colors.text.info)
            Column(Modifier.weight(1f)) {
              // One line: the label without its marks. What it says at length is under it, as markdown.
              Text(plainLine(option.label), fontWeight = FontWeight.Medium)
              option.description?.let { MarkdownMessage(it) }
            }
            if (place < DIGITS.size) Text("${place + 1}", color = colors.text.info)
          }
        }
      }
      if (field.freeText) {
        // One text state per question, kept while the user moves between questions.
        key(question.key, field.id) {
          val text = rememberTextFieldState(draft.texts[field.id].orEmpty())
          LaunchedEffect(Unit) { snapshotFlow { text.text.toString() }.collect { typed -> draft = draft.copy(texts = draft.texts + (field.id to typed)) } }
          if (field.options.isNotEmpty()) Text("Or answer in your own words", color = colors.text.info)
          TextField(state = text, modifier = Modifier.fillMaxWidth().onFocusChanged { typing = it.isFocused })
        }
      }
    }
    autoAnswerLine(agentName, question.autoAnswerAt, now)?.let { Text(it, color = colors.text.warning) }
    // While the thread could not be read the question is only shown: the one that waits may be another.
    if (answerable) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      if (last) DefaultButton(onClick = { onAnswer(answersOf(fields, draft)) }, enabled = canSubmit(fields, draft)) { Text("Submit") }
      else DefaultButton(onClick = { draft = draft.copy(index = index + 1) }) { Text("Next question") }
      if (index > 0) OutlinedButton(onClick = { draft = draft.copy(index = index - 1) }) { Text("Previous") }
      Spacer(Modifier.weight(1f))
      OutlinedButton(onClick = { onAnswer(null) }) { Text("Dismiss without answering") }
    }
    if (last && !canSubmit(fields, draft)) Text("Every question marked as required needs an answer before Submit.", color = colors.text.info)
  }
}
