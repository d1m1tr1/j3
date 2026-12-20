package j3.ui.chat

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import j3.threads.MAX_DECISION_ANSWER
import j3.threads.ThreadDecision
import j3.threads.TranscriptItem
import j3.ui.kit.ButtonKind
import j3.ui.kit.ChatPanelSize
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitField
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import kotlinx.coroutines.launch
import org.jetbrains.jewel.ui.component.Text
import java.text.MessageFormat
import java.util.ResourceBundle

private val labels by lazy { ResourceBundle.getBundle("messages.J3DecisionPanel") }
private fun label(key: String, vararg args: String) = MessageFormat.format(labels.getString(key), *args)

/** The title of a decision card. It always says that the card is not a permission. */
internal fun decisionTitle(open: Int): String =
  (if (open > 1) label("open", open.toString()) else label("heading")) + " · " + label("notPermission")

internal fun decisionText(item: TranscriptItem.Notice, questions: Map<String, String>): String? {
  item.decision?.let { return listOfNotNull(decisionTitle(1), it.question, it.context).joinToString("\n") }
  val reply = item.decisionReply ?: return null
  val title = label(if (reply.answer == null) "dismissed" else "answered")
  return listOfNotNull(title, questions[reply.id], reply.answer).joinToString("\n")
}

@Composable
internal fun DecisionNotice(item: TranscriptItem.Notice, questions: Map<String, String>) {
  val words = decisionText(item, questions) ?: return
  Column(verticalArrangement = Arrangement.spacedBy(S.s1)) {
    Text(words.substringBefore('\n'), color = Kit.colors.inkMuted, style = Kit.type.secondary)
    if ('\n' in words) Text(words.substringAfter('\n'), style = Kit.type.body)
  }
}

internal fun liveApproval(items: List<TranscriptItem>, running: Boolean): Boolean =
  running && newestTurn(items).any { it is TranscriptItem.Permission && !it.resolved }

private class DecisionDraft {
  var choice by mutableStateOf<String?>(null)
  var words by mutableStateOf("")
  var saving by mutableStateOf(false)
  var failed by mutableStateOf(false)
}

/** Give blocking requests priority. Keep each draft when another question takes its place. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DecisionPanel(
  pending: List<ThreadDecision>, answerable: Boolean, blocked: Boolean, save: suspend (ThreadDecision, String?) -> Boolean,
) {
  if (pending.isEmpty()) return
  val drafts = pending.map { key(it) { remember { DecisionDraft() } } }
  var selected by remember { mutableStateOf<String?>(null) }
  var expanded by remember { mutableStateOf(true) }
  val scope = rememberCoroutineScope()
  if (blocked) return
  val index = pending.indexOfFirst { it.id == selected }.coerceAtLeast(0)
  val question = pending[index]
  val draft = drafts[index]
  val enabled = answerable && !draft.saving
  fun submit(answer: String?) {
    if (!answerable || draft.saving) return
    draft.saving = true
    draft.failed = false
    scope.launch {
      if (!save(question, answer)) {
        draft.failed = true
        draft.saving = false
      }
    }
  }
  val dim = Kit.colors.inkMuted
  Column(
    Modifier.fillMaxWidth().heightIn(max = ChatPanelSize.choicesHeight)
      .border(KitSpace.stroke, Kit.colors.border, RoundedCornerShape(KitRadius.dp.card))
      .padding(horizontal = S.s3, vertical = S.s2),
    verticalArrangement = Arrangement.spacedBy(S.s1),
  ) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s1)) {
      val title = decisionTitle(pending.size)
      Text(title, style = Kit.type.bodyStrong, modifier = Modifier.weight(1f))
      if (pending.size > 1) KitButton(label("next"), { selected = pending[(index + 1) % pending.size].id }, kind = ButtonKind.Ghost)
      KitButton(label(if (expanded) "collapse" else "expand"), { expanded = !expanded }, kind = ButtonKind.Ghost)
    }
    if (!expanded) {
      Text(question.question, style = Kit.type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
      return@Column
    }
    key(question) {
      Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(S.s1)) {
        Text(question.question, style = Kit.type.bodyStrong)
        question.context?.let { Text(it, color = dim, style = Kit.type.secondary) }
        for (option in question.options) {
          QuestionChoice(draft.choice == option, false, enabled, {
            draft.words = ""
            draft.choice = option
          }) { Text(option, style = Kit.type.body) }
        }
        KitField(draft.words, {
          draft.words = it
          draft.choice = null
        }, Modifier.fillMaxWidth(), placeholder = label("own"), enabled = enabled)
        val answer = draft.choice ?: draft.words.trim()
        val long = answer.length > MAX_DECISION_ANSWER
        if (long) Text(label("limit", MAX_DECISION_ANSWER.toString()), color = Kit.colors.warning, style = Kit.type.secondary)
        if (draft.failed) Text(label("failed"), color = Kit.colors.warning, style = Kit.type.secondary)
        Text(label("scope"), color = dim, style = Kit.type.secondary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalArrangement = Arrangement.spacedBy(S.s1)) {
          KitButton(label("answer"), { submit(answer) }, kind = ButtonKind.Primary, enabled = enabled && answer.isNotEmpty() && !long)
          KitButton(label("dismiss"), { submit(null) }, enabled = enabled)
        }
      }
    }
  }
}
