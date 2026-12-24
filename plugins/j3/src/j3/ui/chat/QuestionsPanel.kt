package j3.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.selectableGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import j3.threads.AskedQuestion
import j3.threads.QuestionAnswer
import j3.threads.QuestionSet
import j3.threads.QuestionSetReply
import j3.ui.kit.ButtonKind
import j3.ui.kit.ChatPanelSize
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitField
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.TRIGGER_CHEVRON
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitPress
import j3.ui.kit.partShown
import j3.ui.kit.rememberRowShown
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * The questions of the agent over the message box (#92; board FluentTools, F2): up to four, one of them open, beside one picture. The card says that an
 * answer allows nothing. It never takes the keyboard by itself.
 */

/** The least width at which the picture stands beside the questions. */
private const val BESIDE_FROM = 480

private val PICK_ICON = listOf("M3.5 8.5l3 3 6-7")
private val CHEVRON_ICON = listOf("M6 4l4 4-4 4")
private val DIGIT_KEYS = listOf(Key.One, Key.Two, Key.Three, Key.Four)

/** What the user has done in the card of one set. It is kept while another card stands before this one. */
private class QuestionsDraft(set: QuestionSet, aside: Boolean) {
  var state by mutableStateOf(QuestionsCardState(set, collapsed = aside))

  /** The question that is open; null for none: each has an answer. */
  var open by mutableStateOf(set.questions.firstOrNull()?.id)
  var saving by mutableStateOf(false)
}

/**
 * The card of [set]; nothing for null. [aside]: the last message that the user wrote since the questions came; each makes the card small. [blocked]: a request that
 * holds the turn stands before it. [room]: see [questionsRoom]. [send] saves the answers, or with null the dismissal, and says whether that worked. [toBox] gives the keyboard to the message box.
 */
@Composable
internal fun QuestionsPanel(
  set: QuestionSet?, aside: String?, answerable: Boolean, blocked: Boolean, send: suspend (QuestionSet, List<QuestionAnswer>?) -> Boolean, room: Dp = ChatPanelSize.questionsHeight, toBox: () -> Unit,
) {
  if (set != null) key(set.id) { QuestionsOf(set, aside, answerable, blocked, send, room, toBox) }
}

@Composable
private fun QuestionsOf(
  set: QuestionSet, aside: String?, answerable: Boolean, blocked: Boolean, send: suspend (QuestionSet, List<QuestionAnswer>?) -> Boolean, room: Dp, toBox: () -> Unit,
) {
  val draft = remember { QuestionsDraft(set, aside != null) }
  // A message that comes while the card is there makes it small. `Expand` opens it again.
  LaunchedEffect(aside) { if (aside != null) draft.state = draft.state.copy(collapsed = true) }
  val scope = rememberCoroutineScope()
  if (blocked) return
  fun submit(dismiss: Boolean) {
    if (!answerable || draft.saving || (!dismiss && !draft.state.canSend)) return
    draft.saving = true
    scope.launch {
      if (!send(set, if (dismiss) null else draft.state.toAnswers())) {
        draft.state = draft.state.withSaveError()
        draft.saving = false
      }
    }
  }
  QuestionsCard(
    draft.state, draft.open, answerable && !draft.saving,
    onState = { draft.state = it }, onOpen = { draft.open = it }, onSend = { submit(dismiss = false) }, onDismiss = { submit(dismiss = true) }, toBox = toBox, room = room,
  )
}

/**
 * How high the questions and the picture may be in a tab that is [tab] high: the box, the queue over it and the head and foot of the card
 * stay in sight. What does not fit scrolls.
 */
internal fun questionsRoom(tab: Dp): Dp = (tab - ChatPanelSize.questionsRest).coerceIn(ChatPanelSize.questionsLeast, ChatPanelSize.questionsHeight)

/** The card for [state] with the question [open] open. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuestionsCard(
  state: QuestionsCardState, open: String?, enabled: Boolean, onState: (QuestionsCardState) -> Unit, onOpen: (String?) -> Unit, onSend: () -> Unit, onDismiss: () -> Unit, toBox: () -> Unit,
  room: Dp = ChatPanelSize.questionsHeight,
) {
  val questions = state.set.questions
  val at = questions.indexOfFirst { it.id == open }
  val question = questions.getOrNull(at)
  var typing by remember { mutableStateOf(false) }
  val focus = remember { FocusRequester() }
  var onSendButton by remember { mutableStateOf(false) }
  /** Enter: on to the next question. It never sends. */
  fun goOn() {
    questions.getOrNull(at + 1)?.let { onOpen(it.id) }
    focus.requestFocus()
  }
  /** Picks the option [by] further than the one that is picked; at an end it stays. */
  fun step(by: Int): Boolean {
    val options = question?.options.orEmpty()
    if (options.isEmpty()) return false
    val now = options.indexOf(state.option(question!!.id))
    onState(state.selectOption(question.id, options[(if (now < 0) (if (by > 0) 0 else options.lastIndex) else now + by).coerceIn(options.indices)]))
    return true
  }
  Column(
    Modifier.fillMaxWidth().border(KitSpace.stroke, Kit.colors.border, RoundedCornerShape(KitRadius.dp.card))
      .semantics { isTraversalGroup = true; contentDescription = questionCount(state.count, "said.one", "said.many") }
      .onPreviewKeyEvent { event ->
        // The button would take it, down and up.
        if (onSendButton && (event.key == Key.Enter || event.key == Key.NumPadEnter) && !event.isMetaPressed && !event.isCtrlPressed) {
          if (event.type == KeyEventType.KeyUp) goOn()
          return@onPreviewKeyEvent true
        }
        if (event.type != KeyEventType.KeyDown || !enabled) return@onPreviewKeyEvent false
        when {
          event.key == Key.Escape -> { toBox(); true }
          event.key == Key.Enter && (event.isMetaPressed || event.isCtrlPressed) -> { if (!state.collapsed) onSend(); true }
          else -> false
        }
      }
      // After its parts: a button that has the focus takes Enter for itself.
      .onKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown || !enabled || state.collapsed || event.isMetaPressed || event.isCtrlPressed || event.isAltPressed || event.isShiftPressed) return@onKeyEvent false
        val digit = DIGIT_KEYS.indexOf(event.key)
        when {
          digit >= 0 && !typing -> question?.options?.getOrNull(digit)?.let { onState(state.selectOption(question.id, it)); true } ?: false
          event.key == Key.DirectionDown -> step(1)
          event.key == Key.DirectionUp -> step(-1)
          // It goes on to the next question, and never sends.
          event.key == Key.Enter && question != null -> {
            goOn()
            true
          }
          else -> false
        }
      }
      .focusRequester(focus).focusable()
      .padding(horizontal = S.s3, vertical = S.s2),
    verticalArrangement = Arrangement.spacedBy(S.s2),
  ) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
      // Read out once when it comes. It takes no focus.
      Row(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite; contentDescription = questionCount(state.count, "said.one", "said.many") }, horizontalArrangement = Arrangement.spacedBy(S.s1)) {
        BasicText(state.heading, style = Kit.type.bodyStrong.copy(color = Kit.colors.ink), maxLines = 1)
        if (state.collapsed) BasicText("· ${questions.first().question}", style = Kit.type.body.copy(color = Kit.colors.inkMuted), maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      WordLink(questionWord(if (state.collapsed) "expand" else "collapse")) { onState(state.toggleCollapse()) }
      if (state.collapsed && enabled) WordLink(questionWord("dismiss"), onDismiss)
    }
    if (state.collapsed) {
      state.errorLine?.let { BasicText(it, style = Kit.type.secondary.copy(color = Kit.colors.warning)) }
      return@Column
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
      val beside = maxWidth >= BESIDE_FROM.dp
      val picture = state.set.pictureCopy
      val scroll = Modifier.heightIn(max = room).verticalScroll(rememberScrollState())
      if (picture == null) QuestionList(state, open, enabled, onState, onOpen, { typing = it }, Modifier.fillMaxWidth().then(scroll))
      else if (beside) Row(Modifier.fillMaxWidth().then(scroll), horizontalArrangement = Arrangement.spacedBy(S.s4)) {
        QuestionPicture(picture, state.set.pictureName.orEmpty(), Modifier.width(ChatPanelSize.questionPicture))
        QuestionList(state, open, enabled, onState, onOpen, { typing = it }, Modifier.weight(1f))
      }
      else Column(Modifier.fillMaxWidth().then(scroll), verticalArrangement = Arrangement.spacedBy(S.s2)) {
        QuestionPicture(picture, state.set.pictureName.orEmpty(), Modifier.fillMaxWidth())
        QuestionList(state, open, enabled, onState, onOpen, { typing = it }, Modifier.fillMaxWidth())
      }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalArrangement = Arrangement.spacedBy(S.s1), itemVerticalAlignment = Alignment.CenterVertically) {
      KitButton(questionWord("send"), onSend, Modifier.onFocusChanged { onSendButton = it.hasFocus }, kind = if (state.canSend) ButtonKind.Primary else ButtonKind.Default, enabled = enabled && state.canSend)
      KitButton(questionWord("dismiss"), onDismiss, enabled = enabled)
      if (state.canSend) state.openWarning?.let { BasicText(it, style = Kit.type.secondary.copy(color = Kit.colors.inkMuted)) }
    }
    state.errorLine?.let { BasicText(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = Kit.type.secondary.copy(color = Kit.colors.warning)) }
    BasicText(state.noticeLine, style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
  }
}

/** The questions one under the other: [open] with its options, each other on one line. */
@Composable
private fun QuestionList(state: QuestionsCardState, open: String?, enabled: Boolean, onState: (QuestionsCardState) -> Unit, onOpen: (String?) -> Unit, onTyping: (Boolean) -> Unit, modifier: Modifier) {
  Column(modifier) {
    for (each in state.set.questions) key(each.id) {
      if (each.id == open) OpenQuestion(each, state.option(each.id), state.ownWords(each.id), enabled, onPick = { onState(state.selectOption(each.id, it)) }, onText = { onState(state.setFreeText(each.id, it)) }, onTyping = onTyping)
      else ClosedQuestion(each, state.picks[each.id]) { onOpen(each.id) }
    }
  }
}

/** The question that is open: its options with the one that is [picked], and a field with the user's [own] words. */
@Composable
private fun OpenQuestion(question: AskedQuestion, picked: String?, own: String, enabled: Boolean, onPick: (String) -> Unit, onText: (String) -> Unit, onTyping: (Boolean) -> Unit) {
  Column(Modifier.fillMaxWidth().padding(vertical = S.s1), verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
    BasicText(question.question, Modifier.padding(bottom = S.s1), style = Kit.type.bodyStrong.copy(color = Kit.colors.ink))
    question.context?.let { BasicText(it, Modifier.padding(bottom = S.s1), style = Kit.type.secondary.copy(color = Kit.colors.inkMuted)) }
    Column(Modifier.fillMaxWidth().semantics { selectableGroup() }) {
      for (option in question.options) OptionRow(option, on = picked == option, enabled) { onPick(option) }
    }
    KitField(
      own, onText, Modifier.fillMaxWidth().padding(vertical = S.s1).onFocusChanged { onTyping(it.hasFocus) },
      placeholder = questionWord("own"), enabled = enabled,
    )
  }
}

/** An option, with its mark when it is picked. The arrows and the digits of the card pick it, so it is no Tab stop of its own. */
@Composable
private fun OptionRow(text: String, on: Boolean, enabled: Boolean, onPick: () -> Unit) {
  val state = rememberRowShown()
  val shown = state.partShown()
  val shape = RoundedCornerShape(KitRadius.dp.control)
  Row(
    Modifier.fillMaxWidth().clip(shape).background(if (on) Kit.colors.selection else if (enabled && shown.hovered) Kit.colors.surfaceControl else Color.Transparent, shape)
      .semantics { selected = on }.focusProperties { canFocus = false }
      .kitPress(state, null, Role.RadioButton, enabled, onClick = onPick)
      .padding(horizontal = S.s2, vertical = S.s1),
    horizontalArrangement = Arrangement.spacedBy(S.s2),
  ) {
    Box(Modifier.size(Kit.size.icon.dp)) { if (on) LineIcon(PICK_ICON, Kit.colors.ink) }
    BasicText(text, style = Kit.type.body.copy(color = Kit.colors.ink))
  }
}

/** A question that is not open, on one line: a press opens it. */
@Composable
private fun ClosedQuestion(question: AskedQuestion, answer: String?, onOpen: () -> Unit) {
  val state = rememberRowShown()
  val shown = state.partShown()
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val end = answer?.takeIf { it.isNotBlank() } ?: questionWord("open")
  Row(
    Modifier.fillMaxWidth().heightIn(min = Kit.size.row1.dp).kitFocusRing(shown.ring, shape).clip(shape).background(if (shown.hovered) Kit.colors.surfaceControl else Color.Transparent, shape)
      .kitPress(state, "${question.question}, $end", Role.Button, true, onClick = onOpen),
    horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically,
  ) {
    LineIcon(CHEVRON_ICON, Kit.colors.inkMuted, size = TRIGGER_CHEVRON.toFloat())
    BasicText(question.question, Modifier.weight(1f), style = Kit.type.body.copy(color = Kit.colors.ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
    BasicText(end, Modifier.widthIn(max = ChatPanelSize.questionAnswer), style = Kit.type.secondary.copy(color = Kit.colors.inkMuted), maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

/** The picture of the set, as it was when the agent asked, with its name under it. A press opens it in a tab, and does nothing else. */
@Composable
private fun QuestionPicture(path: String, name: String, modifier: Modifier) {
  val scale = LocalDensity.current.density
  val key = "question|$path|$scale"
  val shown by produceState(MessagePictureStore.get(key), key) { value = withContext(Dispatchers.IO) { currentMessagePicture(key, path, 1, scale) } }
  val open = LocalOpenPicture.current
  val state = rememberRowShown()
  val shape = RoundedCornerShape(KitRadius.dp.control)
  Column(modifier, verticalArrangement = Arrangement.spacedBy(S.s1)) {
    shown?.let { picture ->
      Image(
        picture.bitmap, contentDescription = null, contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxWidth().aspectRatio(picture.bitmap.width.toFloat() / picture.bitmap.height.coerceAtLeast(1))
          .kitFocusRing(state.partShown().ring, shape).clip(shape).background(Color.White).border(KitSpace.stroke, Kit.colors.border, shape)
          .kitPress(state, questionWord("picture", name), Role.Button, open != null, onClick = { open?.invoke(path) }),
      )
    }
    BasicText(name, style = Kit.type.secondary.copy(color = Kit.colors.inkMuted), maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

/** The answers in the chat, each under its question. [set]: the questions; null when they are not shown any more. */
@Composable
internal fun AnsweredQuestions(reply: QuestionSetReply, set: QuestionSet?) {
  val count = set?.questions?.size ?: reply.answers.size
  val muted = Kit.type.secondary.copy(color = Kit.colors.inkMuted)
  if (reply.dismissed) {
    BasicText(questionCount(count, "dismissed.one", "dismissed.many"), style = Kit.type.body.copy(color = Kit.colors.inkMuted))
    return
  }
  val given = reply.answers.associate { it.questionId to it.answer }
  Column(verticalArrangement = Arrangement.spacedBy(S.s1)) {
    BasicText(questionCount(count, "answered.one", "answered.many"), style = muted)
    for (question in set?.questions.orEmpty()) {
      BasicText(question.question, Modifier.padding(top = S.s1), style = muted)
      val answer = given[question.id]?.takeIf { it.isNotBlank() }
      BasicText(answer ?: questionWord("notAnswered"), style = Kit.type.body.copy(color = if (answer == null) Kit.colors.inkMuted else Kit.colors.ink))
    }
  }
}
