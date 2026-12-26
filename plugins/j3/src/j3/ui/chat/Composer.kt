package j3.ui.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.intellij.ide.PasteProvider
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.ide.CopyPasteManager
import j3.agents.Attachment
import j3.permissions.description
import j3.permissions.label
import j3.permissions.warning
import j3.review.ReviewComment
import j3.sessions.QueuedMessage
import j3.ui.Dropped
import j3.ui.LocalBoxDrops
import j3.ui.dropWord
import j3.ui.kit.ComposerLimits
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip
import j3.ui.kit.RoundKind
import java.awt.Image
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.bridge.actionSystem.ComposePasteProvider
import org.jetbrains.jewel.ui.util.addUndoRedoSemantics
import org.jetbrains.jewel.foundation.InternalJewelApi
import org.jetbrains.jewel.foundation.actionSystem.provideData
import org.jetbrains.jewel.ui.component.Text

/** A review comment as a chip: `ShareLink.kt:41–44 · “use Instant, not Date”`. */
fun commentChip(comment: ReviewComment): String {
  val lines = if (comment.startLine == comment.endLine) "${comment.startLine}" else "${comment.startLine}–${comment.endLine}"
  val note = comment.text.lineSequence().first().let { if (it.length > 32) it.take(32) + "…" else it }
  return "${comment.path.substringAfterLast('/')}:$lines · “$note”"
}

/** The queued message that ⌥↑ takes back into the box: the one that was queued last. */
fun newestQueued(queued: List<QueuedMessage>): QueuedMessage? = queued.lastOrNull()

/**
 * The box after a queued message was taken back into it: what was in the [box] stays in front, a blank line between,
 * and the message's files join the ones already attached. Two copies of one file are one.
 */
fun editedDraft(box: Draft, queued: QueuedMessage): Draft = Draft(
  text = when {
    box.text.isBlank() -> queued.text
    queued.text.isBlank() -> box.text
    else -> box.text.trimEnd() + "\n\n" + queued.text
  },
  attachments = (box.attachments + queued.attachments).distinctBy { it.source ?: it.path },
)

/**
 * The box after a first message came [back] to it, because the thread did not start: the message in front, what was
 * typed since behind it, and its files with the ones attached since. A box that still holds the message stays as it is.
 */
fun backInBox(box: Draft, back: Draft): Draft = Draft(
  text = when {
    box.text.isBlank() || box.text == back.text -> back.text
    back.text.isBlank() -> box.text
    else -> back.text.trimEnd() + "\n\n" + box.text
  },
  attachments = (back.attachments + box.attachments).distinctBy { it.source ?: it.path },
)

/** What a paste holds that is not for the text: files copied in a file manager, or a picture. Null when it is text. */
internal sealed interface Pasted {
  class Files(val files: List<Path>) : Pasted
  class Picture(val image: Image) : Pasted
  class LongText(val text: String) : Pasted
}

/** Reads the clipboard for [Pasted]. */
private fun pasted(): Pasted? = pastedFrom(try { CopyPasteManager.getInstance().contents } catch (_: Exception) { null })

/** What [contents] hold for the box. Text wins over a picture: programs that copy text often add a picture of it. */
internal fun pastedFrom(contents: Transferable?): Pasted? {
  if (contents == null) return null
  return try {
    when {
      contents.isDataFlavorSupported(DataFlavor.javaFileListFlavor) ->
        (contents.getTransferData(DataFlavor.javaFileListFlavor) as? List<*>)?.filterIsInstance<File>()?.map { it.toPath() }?.takeIf { it.isNotEmpty() }?.let { Pasted.Files(it) }
      contents.isDataFlavorSupported(DataFlavor.stringFlavor) ->
        (contents.getTransferData(DataFlavor.stringFlavor) as? String)?.takeIf(::becomesTextChip)?.let { Pasted.LongText(it) }
      contents.isDataFlavorSupported(DataFlavor.imageFlavor) -> (contents.getTransferData(DataFlavor.imageFlavor) as? Image)?.let { Pasted.Picture(it) }
      else -> null
    }
  }
  catch (_: Exception) {
    null
  }
}

/** One paste in the box: what the box takes for itself (files, a picture) is not also pasted as text. */
internal fun pasteInBox(takenByBox: () -> Boolean, pasteText: () -> Unit) {
  if (!takenByBox()) pasteText()
}

/**
 * The paste of the box, as the platform's Paste action finds it. The panel j3 is drawn in answers that action itself
 * and pastes text only, and the key never reaches the box: so the box answers it first, and hands text on to [text].
 */
private class BoxPasteProvider(private val text: PasteProvider, private val takenByBox: () -> Boolean) : PasteProvider {
  override fun performPaste(dataContext: DataContext) = pasteInBox(takenByBox) { if (text.isPastePossible(dataContext)) text.performPaste(dataContext) }
  // A picture may be there when no text is: what is there is only looked at when the paste happens.
  override fun isPastePossible(dataContext: DataContext): Boolean = true
  override fun isPasteEnabled(dataContext: DataContext): Boolean = true
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
}

/** A clipboard picture as one that can be written to a file; null for one over 40 megapixels. */
internal fun buffered(image: Image): BufferedImage? {
  val width = image.getWidth(null)
  val height = image.getHeight(null)
  if (width <= 0 || height <= 0 || width.toLong() * height > PASTED_PICTURE_MAX_PIXELS) return null
  if (image is BufferedImage) return image
  val copy = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
  val graphics = copy.createGraphics()
  graphics.drawImage(image, 0, 0, null)
  graphics.dispose()
  return copy
}

/** The most pixels of a pasted picture: 40 megapixels. */
internal const val PASTED_PICTURE_MAX_PIXELS = 40_000_000L

/** What the box says when a message is typed for a settled thread: the session takes none ([j3.sessions.ThreadSession.submit]). */
internal const val SETTLED_REFUSAL = "Not sent: this thread is settled. Reopen it in Threads, then send again."

/** What the box says when the session took nothing and the thread is not known to be settled: its agent or the thread itself went in this moment. */
internal const val NOT_TAKEN_REFUSAL = "Not sent: this thread does not take a message now."

/** Applies a suggestion to the composer. A release only checks whether the box takes the key. */
internal fun TextFieldState.suggestionKey(key: Key, current: Suggesting, press: Boolean, menu: Boolean): Suggesting? {
  if (key != Key.Tab && key != Key.DirectionRight && key != Key.Escape) return null
  val now = text.toString()
  if (key == Key.Escape) {
    val (next, did) = current.escape(now)
    if (!did.taken) return null
    if (press && did.clears) clearText()
    return if (press) next else current
  }
  val (next, take) = if (key == Key.Tab) current.tab(now, menu) else current.right(now, menu)
  if (take == null) return null
  if (!press) return current
  edit {
    replace(0, length, take)
    selection = TextRange(take.length)
  }
  return next
}

/**
 * Where the user types: one box holding what is waiting to go out (queued follow-ups, review comments), the text, and
 * under it who answers and how much they may do. Enter sends, Shift+Enter starts a new line. While a turn runs the
 * same action queues the message, and Stop sits beside it.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class, org.jetbrains.jewel.foundation.InternalJewelApi::class)
@Composable
fun Composer(
  state: ChatState, model: ChatViewModel, chooseFiles: (() -> List<Path>)? = null,
  /** Since when the card of the request Enter is for has been seen, as [System.nanoTime] in milliseconds; null while it is not seen. */
  approvalSeenSince: () -> Long? = { null },
  /** Presses or releases `Start after clone` in the tab of a clone. */
  startAfterClone: (Boolean) -> Unit = {},
  /** The box is the one of the form of a thread that has no message: its first line says where the thread works, Enter is a new line and ⌘⏎ starts. */
  form: Boolean = false,
  /** Adds a project in a way of [j3.projects.ADD_PROJECT_WAYS], from the project chooser of the form. */
  addProject: (String) -> Unit = {},
  /** What the picker knows of the agents and how it asks. */
  agents: AgentPickerActions = AgentPickerActions(),
  /** A click of the chip of the selection: its tab comes forward at the lines. */
  showSelection: () -> Unit = {},
  /** What the line about a stay in the terminal does (#30). */
  visit: VisitActions = VisitActions(),
  /** What the box held left it: as a message, sent, queued or steered, or as the answer to a question. On the UI thread. */
  onSent: () -> Unit = {},
  /** Goes up when the box is to have the keyboard. */
  focusAsked: Int = 0,
) {
  val input = rememberTextFieldState()
  // The suggested next message of the turn that ended: view state, and gone with the next turn. Nothing of it is stored.
  var suggesting by remember { mutableStateOf(Suggesting(emptyList(), over = true)) }
  // Of no turn yet: a thread whose last turn has no time of its end is a turn too.
  var suggestingOf by remember { mutableStateOf<Any?>(NO_TURN_YET) }
  /** The suggestion that the box has drawn. */
  val drawnOffer = remember { DrawnOffer() }
  val pressed = remember { MutableSharedFlow<String>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST) }
  // Every change of the prompt that is no take of a suggestion is the user's: typing, a paste, a prompt called back.
  LaunchedEffect(Unit) { snapshotFlow { input.text.toString() }.collect { suggesting = suggesting.edited(it) } }
  // While a clone makes the folder there is nothing to attach from it and no place to start in.
  val clone = state.firstSteps?.clone
  // When the box was last touched, for Enter on a request: see below, where the keys are read.
  var quietSince by remember { mutableStateOf(monotonicMs()) }
  fun touched() {
    quietSince = monotonicMs()
  }
  var recall by remember { mutableStateOf(Recall()) }
  val scope = rememberCoroutineScope()
  var attachments by remember { mutableStateOf(emptyList<Attachment>()) }
  /** What the chips say about the attached files, by path. */
  var facts by remember { mutableStateOf(emptyMap<String, AttachmentFacts>()) }
  /** Why something was not attached or not sent; shown for a few seconds. */
  var refusal by remember { mutableStateOf<String?>(null) }
  var sending by remember { mutableStateOf(false) }
  LaunchedEffect(refusal) {
    if (refusal != null) {
      delay(REFUSAL_SHOWN_MS)
      refusal = null
    }
  }
  // What was pasted or dropped and is not in the box yet: saving and checking it can take long.
  var takingIn by remember { androidx.compose.runtime.mutableIntStateOf(0) }
  /** Which part of the text the user wrote. */
  val typedText = remember { TypedText() }
  /** What was offered is over: a take that nobody changed leaves the box. What the user wrote stays. */
  fun withdraw() {
    if (suggesting.stands(input.text.toString())) input.clearText()
    suggesting = suggesting.written()
  }
  LaunchedEffect(state.suggestionsOf, state.suggestions, state.offers) {
    // A turn, a card or a message in the queue came since: also when the next suggestions are there already.
    if (suggesting.at != state.offers) withdraw()
    if (suggestingOf != state.suggestionsOf) {
      suggestingOf = state.suggestionsOf
      // With something in the prompt when the turn ends, the user is writing their own: nothing is suggested for this turn.
      // And with a file attached, it has what it needs too.
      suggesting = Suggesting(state.suggestions, at = state.offers).edited(input.text.toString()).let { if (attachments.isNotEmpty() || takingIn > 0) it.attached() else it }
    }
    else suggesting = suggesting.withAll(state.suggestions)
  }
  // Whether somebody could see a suggestion here: without that j3 makes no request for one.
  val boxKey = remember { Any() }
  val showing by rememberUpdatedState(j3.ui.kit.LocalPanelShowing.current)
  val window by rememberUpdatedState(androidx.compose.ui.platform.LocalWindowInfo.current)
  val waiting by rememberUpdatedState(state.comments.isNotEmpty() || state.quotes.isNotEmpty())
  fun boxNow() = j3.sessions.BoxView(
    shown = showing?.value != false, focused = window.isWindowFocused,
    empty = input.text.isEmpty() && attachments.isEmpty() && !waiting && !sending && takingIn == 0,
  )
  val boxView = boxNow()
  LaunchedEffect(model, boxView) { model.boxSeen(boxKey, boxView) }
  DisposableEffect(model) { onDispose { model.boxSeen(boxKey, null) } }
  // What was offered here and is over by the user's hand is over in the other windows of the thread, too.
  LaunchedEffect(suggesting.over) { if (suggesting.over && suggesting.all.isNotEmpty()) model.suggestionsDone(suggesting.at) }
  // Whatever attaches something, a file picked, a paste that became a chip, a draft that came back with its files: the suggested message goes for this turn.
  LaunchedEffect(attachments) { if (attachments.isNotEmpty()) suggesting = suggesting.attached() }
  LaunchedEffect(model.threadId, attachments) { ComposerDev.chips[model.threadId] = attachments.map { it.name } }
  val attaching = remember { Mutex() }
  // Done when the saved draft is in the box, or was found to be none. Text and files put in from outside wait for it: put
  // in earlier, they would count as the user's draft and the saved words would be written over.
  val draftShown = remember(model.threadId) { kotlinx.coroutines.CompletableDeferred<Unit>() }
  /** [attach], over when the files are among the attachments. */
  suspend fun attachNow(files: List<Path>) {
    draftShown.await()
    // One at a time: each is checked against everything attached before it, so two that overlap cannot both
    // take the last free place.
    attaching.withLock {
      val result = model.attach(files, attachments)
      attachments = (attachments + result.attachments).distinctBy { it.path }
      facts = facts + result.facts
      result.refusal?.let { refusal = it }
    }
  }
  /** Takes something of the user's into the box with [work]. From this moment on the box is not empty, and no suggestion is needed. */
  fun takesIn(work: suspend () -> Unit) {
    takingIn++
    model.boxSeen(boxKey, boxNow())
    model.suggestionsDone(suggesting.at)
    suggesting = suggesting.attached()
    scope.launch {
      try { work() }
      finally {
        takingIn--
        // Said here: when nothing came of it, the box is drawn as it was before, and nobody would hear that it is empty again.
        model.boxSeen(boxKey, boxNow())
      }
    }
  }
  /** Attaches files the user picked, pasted or dropped. The ones that cannot be attached are refused with the reason. */
  fun attach(files: List<Path>) {
    if (files.isNotEmpty()) takesIn { attachNow(files) }
  }
  fun paste(pasted: Pasted) {
    when (pasted) {
      is Pasted.Files -> attach(pasted.files)
      // Written to a file and shown as a chip at once: nothing is put in the box. Where that cannot be, it is pasted as text.
      is Pasted.LongText -> {
        // Until it is in the box, as a chip or as text, the model holds it: a box that goes away meanwhile keeps it in its draft.
        model.pastePending(pasted.text)
        takesIn {
          try {
            val file = model.savePastedText(pasted.text)
            // The file is checked as any attachment is, here and not on the side: a file that is refused is text again.
            val added = if (file == null) null else attaching.withLock {
              model.attach(listOf(file), attachments).also { result ->
                attachments = (attachments + result.attachments).distinctBy { it.path }
                facts = facts + result.facts
              }
            }
            if (longPaste(agentTakesFiles = true, saved = added?.attachments?.isNotEmpty() == true) != LongPaste.CHIP) {
              // At the caret, and in place of nothing: what is selected by now is not what the paste was for.
              input.edit { replace(selection.end, selection.end, pasted.text) }
              refusal = "The pasted text could not be made into a file, so it stays in the message."
            }
          }
          finally {
            model.pasteSettled(pasted.text)
          }
        }
      }
      is Pasted.Picture -> takesIn {
        val file = withContext(Dispatchers.Default) { buffered(pasted.image) }?.let { model.savePastedImage(it) }
        if (file == null) refusal = "The picture on the clipboard could not be saved, so it was not attached." else attach(listOf(file))
      }
    }
  }
  /** A paste in the box: true when the box took it for itself, so it is not pasted as text too. */
  val takePaste by rememberUpdatedState<() -> Boolean> {
    val pasted = pasted()
    // A long text goes to the agent as a file. An agent that takes no files gets it as text: the paste is then not the box's.
    val mine = pasted != null && (pasted !is Pasted.LongText || longPaste(state.takes.files, saved = true) == LongPaste.CHIP)
    if (mine) paste(pasted!!)
    mine
  }
  @OptIn(InternalJewelApi::class)
  val pasteProvider = remember { BoxPasteProvider(ComposePasteProvider()) { takePaste() } }
  fun show(text: String) {
    input.edit {
      replace(0, length, text)
      selection = TextRange(length)
    }
    // Words of the user's that come back, or a prompt: no suggestion, whatever they say.
    if (text.isNotEmpty()) suggesting = suggesting.written()
    touched()
  }
  /** [steer] hands the message to the agent in the turn it is in; otherwise it is sent, or queued behind that turn. */
  fun send(steer: Boolean = false) {
    // A message on its way is a touch of the box, whoever sends it: the key, a button, a click on Steer.
    touched()
    // An unchanged suggestion goes as one: it answers nothing, and the session refuses it when its moment is over.
    val take = if (suggesting.stands(input.text.toString())) j3.sessions.SuggestionTake(suggesting.at) else null
    if (take != null && (state.question != null || state.offers != take.offered)) return withdraw()
    // A question of one field that takes free text waits: what is typed answers it, in the user's own words. The mode
    // is not touched. With anything else in the box, or a command, the press is a message as ever ([boxAnswers]).
    val asked = state.question
    if (asked != null && state.takesAnswers && !sending) {
      val typed = input.text.toString()
      val words = boxAnswers(asked.fields.singleOrNull(), asked.fields.size, state.permissionMode, typed, attachments.size, state.comments.size,
                             // A quoted block in the box makes the press a message, as a selection does: the block goes with it.
                             state.selection != null || state.pinned.isNotEmpty() || state.quotes.isNotEmpty(), model.pastePending, steer)
      if (words != null) {
        sending = true
        scope.launch {
          try {
            // Emptied only when the agent has the answer, and only if the box still holds what left.
            if (model.answerInWords(asked.key, words)) {
              onSent()
              boxAfterSent(input.text.toString(), typed)?.let {
                input.clearText()
                model.boxEmptied()
              }
            }
            else refusal = "Not answered: the question waits no longer. What you typed is still here."
          }
          finally {
            sending = false
          }
        }
        return
      }
    }
    // Nobody would answer: what was typed stays in the box.
    if (state.missingAgent != null) return
    // Nor here, and the line over the box says how to get one.
    if (state.noAgent) return model.askForAgent()
    // The folder is still being cloned: the thread starts when it is there, by itself when that was pressed.
    if (clone != null) return
    // No agent is started where there is no folder: what was typed stays in the box.
    if (state.gone != null) {
      refusal = "Not sent: this thread's folder is gone."
      return
    }
    // The session takes no message for a settled thread: what was typed stays in the box.
    if (state.settled) {
      refusal = SETTLED_REFUSAL
      return
    }
    // A long paste is still being made into a file: the message would go without it.
    if (model.pastePending) {
      refusal = "The pasted text is still being attached. Send again in a moment."
      return
    }
    val text = input.text.toString()
    // A quoted block of another thread is a message by itself: `send as it is`.
    if (text.isBlank() && state.comments.isEmpty() && attachments.isEmpty() && state.quotes.isEmpty()) return
    // The files are looked at once more before the message goes: one may have gone or grown. They, the thread and
    // the review comments are read off this thread.
    if (sending) return
    sending = true
    // What the box holds at the press, words and files together: what is typed or taken out later does not go with it.
    val going = attachments
    val leaving = text
    val quoted = model.quoteIds()
    val typed = typedText.of(text)
    scope.launch {
      try {
        val press = model.pressFromBox(leaving, going, steer, quoted, take, typed)
        if (take?.withdrawn == true) {
          withdraw()
          return@launch
        }
        if (press.problem != null) {
          // Nothing is sent and nothing leaves the box.
          refusal = "Not sent: ${press.problem} Remove it from the message, or put the file back."
          return@launch
        }
        // The session took nothing: the thread was settled in this moment, or the box was written on. What was typed stays in the box.
        if (!press.sent) {
          refusal = if (state.settled) SETTLED_REFUSAL else NOT_TAKEN_REFUSAL
          return@launch
        }
        onSent()
        // Emptied only if it still holds what left: words typed while the message left stay.
        boxAfterSent(input.text.toString(), leaving)?.let {
          input.clearText()
          // Said at once: the same words typed again are a new writing, and a draft.
          model.boxEmptied()
        }
        attachments = attachments - going.toSet()
        recall = Recall()
      }
      finally {
        sending = false
      }
    }
  }
  // The draft: read once when the box appears, then written as the text changes and when the box goes away.
  // An empty new box writes nothing before the read is over, or it would erase the draft it is about to show.
  LaunchedEffect(model.threadId) {
    val draft = model.draftForBox()
    val typed = input.text.toString()
    val after = boxAfterRead(draft, Draft(typed, attachments))
    // Typed or attached while the draft was being read: that is the draft now, with the draft's files.
    if (after.save) {
      attachments = after.box.attachments
      model.saveDraft(after.box.text, after.box.attachments)
      scope.launch { facts = facts + model.facts(after.box.attachments) }
    }
    else if (!after.box.isEmpty) {
      // The text a box got back with its tab stays as it is, its caret too.
      if (typed != after.box.text) show(after.box.text)
      attachments = after.box.attachments
      // On the side: the box is watched for changes from the next line on, and must not wait for file sizes first.
      scope.launch { facts = facts + model.facts(after.box.attachments) }
    }
    draftShown.complete(Unit)
    // A suggestion that was only taken is not the user's writing: it is no draft before the first change.
    snapshotFlow { input.text.toString() to attachments }.drop(1).collect { (text, files) -> if (!suggesting.stands(text)) model.saveDraft(text, files) }
  }
  // Read when the box goes away, not when this was composed.
  val attachedNow by rememberUpdatedState(attachments)
  DisposableEffect(model.threadId) {
    onDispose {
      val left = input.text.toString().takeUnless { suggesting.stands(it) }.orEmpty()
      if (draftShown.isCompleted) model.closeDraft(left, attachedNow) else model.closeUnshown(left, attachedNow)
    }
  }
  var pickerOpen by remember { mutableStateOf(false) }
  val pickerFocus = remember { androidx.compose.ui.focus.FocusRequester() }
  val boxFocus = remember { androidx.compose.ui.focus.FocusRequester() }
  LaunchedEffect(focusAsked) { if (focusAsked > 0) runCatching { boxFocus.requestFocus() } }
  // The form's box has the keyboard when its tab opens, and keeps it when the form gives way to the conversation.
  var wasForm by remember { mutableStateOf(form) }
  LaunchedEffect(form) {
    if (form || wasForm) runCatching { boxFocus.requestFocus() }
    wasForm = form
  }
  // Drops that were left for this box ([ComposerRequests.dropWhenShown]).
  val dropAsked = remember { kotlinx.coroutines.channels.Channel<Dropped>(kotlinx.coroutines.channels.Channel.UNLIMITED) }
  if (form) DisposableEffect(model.threadId) { onDispose { FormSeen.at.remove(model.threadId) } }
  LaunchedEffect(model.threadId) {
    suspend fun take(request: ComposerRequest) {
      request.text?.let { show(it) }
      request.key?.let { pressed.tryEmit(it) }
      request.sent?.let { sent ->
        // Asked here, where the box changes: what was typed while the message left is in the box by now.
        if (attachments == sent.attachments) boxAfterSent(input.text.toString(), sent.text)?.let {
          show(it)
          attachments = emptyList()
          // Said at once: the same words typed again before the box is next read are a new writing.
          model.boxEmptied()
        }
      }
      request.unsay?.let { text ->
        draftShown.await()
        boxAfterSent(input.text.toString(), text)?.let { show(it) }
      }
      if (request.words.isNotEmpty() || request.insert != null) {
        try { draftShown.await() }
        catch (e: kotlinx.coroutines.CancellationException) {
          // This box went away before it had them: the next one takes them.
          for (text in request.words) ComposerRequests.keepWords(model.threadId, text)
          ComposerRequests.keepDropped(model.threadId, request.drop)
          throw e
        }
      }
      for (text in request.words) input.edit {
        val (next, caret) = j3.ui.right.insertIntoDraft(toString(), selection.end, text)
        replace(0, length, next)
        selection = TextRange(caret)
      }
      request.insert?.let { text ->
        input.edit {
          val (next, caret) = j3.ui.right.insertIntoDraft(toString(), selection.end, text)
          replace(0, length, next)
          selection = TextRange(caret)
        }
      }
      request.prompt?.let { text ->
        draftShown.await()
        if (input.text.isEmpty()) show(text)
        else input.edit {
          val (next, caret) = j3.ui.right.insertIntoDraft(toString(), selection.end, text)
          replace(0, length, next)
          selection = TextRange(caret)
        }
        runCatching { boxFocus.requestFocus() }
      }
      request.back?.takeIf { request.owner == null || request.owner === model }?.let { back ->
        draftShown.await()
        // After the press that sent it is over: the box is emptied for that press first, and holds the message after.
        snapshotFlow { sending }.first { !it }
        val merged = backInBox(Draft(input.text.toString(), attachments), back)
        show(merged.text)
        attachments = merged.attachments
        recall = Recall()
        model.backTaken(back)
        scope.launch { facts = facts + model.facts(back.attachments) }
      }
      if (request.attach.isNotEmpty()) attach(request.attach)
      if (request.drop.isNotEmpty()) dropAsked.trySend(Dropped.Files(request.drop))
      if (request.openPicker) pickerOpen = true
      if (request.focus) runCatching { boxFocus.requestFocus() }
      if (request.focusPicker) runCatching { pickerFocus.requestFocus() }
    }
    // What was left for this box while its tab was not on screen is taken first, and once. It is looked for after
    // the box listens: what is left a moment later comes with its own request, and none falls in between.
    ComposerRequests.requests.onSubscription { ComposerRequests.takeLeft(model.threadId)?.let { take(it) } }.collect { request ->
      if (request.threadId != model.threadId) return@collect
      ComposerRequests.takeLeft(model.threadId)?.let { take(it) }
      take(request)
    }
  }
  // One drop after the other, each at the caret as it is then.
  val landing = remember { Mutex() }
  /** Puts dropped [files] into the box: a mention for those of the thread's folder, an attachment for the others. Nothing is sent. */
  fun land(files: List<Path>) {
    takesIn {
      // What is not in the box yet. When the box goes away first, the next one of the thread takes it.
      var left = files
      try {
        landing.withLock {
          draftShown.await()
          val placed = model.placeDrop(files)
          // A message that is on its way leaves first: with other words or files in the box it would not go.
          snapshotFlow { sending }.first { !it }
          if (placed.mentions.isNotEmpty()) input.edit {
            val (next, caret) = insertMentions(toString(), selection.max, placed.mentions)
            replace(0, length, next)
            selection = TextRange(caret)
          }
          left = placed.attach
          touched()
          placed.refusal?.let { refusal = it }
          runCatching { boxFocus.requestFocus() }
          if (left.isNotEmpty()) {
            suggesting = suggesting.attached()
            attachNow(left)
          }
          left = emptyList()
        }
      }
      catch (e: kotlinx.coroutines.CancellationException) {
        ComposerRequests.keepDropped(model.threadId, left)
        throw e
      }
    }
  }
  /** Attaches the pixels of a dropped picture, which has no file: it is saved for the thread first. */
  fun landPicture(image: Image) {
    takesIn {
      var saved: Path? = null
      try {
        withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Default) { saved = buffered(image)?.let { model.savePastedImage(it) } }
      }
      catch (e: kotlinx.coroutines.CancellationException) {
        saved?.let { ComposerRequests.keepDropped(model.threadId, listOf(it)) }
        throw e
      }
      saved?.let { land(listOf(it)) } ?: run { refusal = dropWord("refused.picture") }
    }
  }
  // As the button Attach: not while the folder is being made, and not for an agent that is not there.
  val dropRefused = if (state.missingAgent != null) "refused.agent" else if (clone != null) "refused.clone" else null
  val onDropped by rememberUpdatedState<(Dropped) -> Unit> { what ->
    when {
      dropRefused != null -> refusal = dropWord(dropRefused)
      what is Dropped.Files -> land(what.paths)
      what is Dropped.Picture -> landPicture(what.image)
    }
  }
  val drops = LocalBoxDrops.current
  val dropDrawn by j3.ui.DropDev.shown.collectAsState()
  LaunchedEffect(Unit) { for (what in dropAsked) onDropped(what) }
  LaunchedEffect(drops) { if (drops != null) for (what in drops.arrived) onDropped(what) }
  // The menu a `/` or `@` at the caret opens. Worked out from the text as it is, so it cannot disagree with it.
  val text = input.text.toString()
  val trigger = if (input.selection.collapsed) composerTrigger(text, input.selection.end, skills = state.skillsReader) else null
  // `$`: the skills of the thread's agent, those used in this thread first.
  val skillTrigger = trigger?.kind == TriggerKind.SKILL
  val skills = if (skillTrigger) matchSkills(state.skillsOffered, trigger?.query.orEmpty(), state.usedSkills) else emptyList()
  val commands = if (trigger?.kind == TriggerKind.COMMAND) byPlugin(matchCommands(state.commands, trigger.query)) else emptyList()
  val fileTrigger = trigger?.kind == TriggerKind.FILE
  // Looked up again when the query changes and when the folder has been listed, not on every redraw.
  val files = remember(if (fileTrigger) trigger?.query else null, state.filesRevision) { if (fileTrigger) model.files(trigger?.query ?: "") else emptyList() }
  val rows = if (fileTrigger) files.map(::fileRow) else if (skillTrigger) emptyList() else commands.map(::commandRow)
  val status = if (fileTrigger && rows.isEmpty() && state.filesListing) "Listing files…" else null
  /** The trigger as it was when Esc closed its menu; the menu stays closed until the trigger changes. */
  var dismissed by remember { mutableStateOf<Trigger?>(null) }
  var selectedRow by remember { mutableStateOf(0) }
  LaunchedEffect(trigger) {
    selectedRow = 0
    dismissed = keptDismissal(trigger, dismissed)
  }
  // Each time a file menu comes up, also after Esc and more typing: the folder may have changed since.
  val fileMenu = fileTrigger && trigger != dismissed
  LaunchedEffect(fileMenu) { if (fileMenu) model.fileMenuOpened() }
  // The menu of the skills is there also with nothing that matches: it says so in one row.
  val skillMenu = skillMenuShown(trigger, dismissed, state.skillsOffered.size)
  // Each time a `$` is typed the skills are read again, off the UI thread: a skill may have been added since, also the first one.
  val skillsAsked = skillsAsked(trigger, dismissed)
  LaunchedEffect(skillsAsked) { if (skillsAsked) model.readSkillsAgain() }
  val heldKey = remember { HeldKey<Key>() }
  val picks = if (skillTrigger) skills.size else rows.size
  val menu = if (skillTrigger) skillMenu && skills.isNotEmpty() else menuOpen(trigger, rows.size + (if (status != null) 1 else 0), dismissed)
  val selected = selectedRow.coerceIn(0, (picks - 1).coerceAtLeast(0))
  fun pick(index: Int) {
    val at = trigger ?: return
    val insert = (if (fileTrigger) files.getOrNull(index)?.let(::mention)
                  else if (skillTrigger) skills.getOrNull(index)?.let { j3.setup.skillMention(state.skillAgent, it) }
                  else commands.getOrNull(index)?.let(::commandText)) ?: return
    val (picked, caret) = applyPick(text, at, insert)
    input.edit {
      replace(0, length, picked)
      selection = TextRange(caret)
    }
  }
  /** The keys a menu takes while it is open, before anything else sees them: none of them may send the message. */
  fun menuKey(event: KeyEvent): Boolean {
    // The one row `No skill named …` takes Esc alone: every other key does in the box what it does without a menu.
    if (skillMenu && skills.isEmpty()) {
      if (event.key != Key.Escape || !skillMenuTakes(0, enter = false)) return false
      if (event.type == KeyEventType.KeyDown) dismissed = trigger
      return true
    }
    if (!menu) return false
    val down = event.type == KeyEventType.KeyDown
    when (event.key) {
      Key.DirectionUp -> if (down) selectedRow = menuMove(selected, picks, up = true)
      Key.DirectionDown -> if (down) selectedRow = menuMove(selected, picks, up = false)
      Key.Tab -> if (down) { heldKey.take(event.key); pick(selected) }
      Key.Enter -> if (event.isShiftPressed) return false else if (down) { heldKey.take(event.key); pick(selected) }
      Key.Escape -> if (down) dismissed = trigger
      else -> return false
    }
    return true
  }
  fun suggestionKey(key: Key, press: Boolean): Boolean {
    // What came in this very moment and is not drawn yet was not read: nothing is taken. Nor before the draft is there: the
    // user's own words of before go first, and nothing may be saved in their place. The press does nothing then: as an ordinary
    // Tab it would write into the empty box.
    val offer = suggesting.offered(input.text.toString())
    if (offer != null && (key == Key.Tab || key == Key.DirectionRight) && !menu && (!draftShown.isCompleted || offer != drawnOffer.text)) return true
    val next = input.suggestionKey(key, suggesting, press, menu) ?: return false
    if (press) {
      suggesting = next
      if (key != Key.Escape) {
        touched()
        typedText.took(input.text.toString())
        model.suggestionTaken(input.text.toString())
      }
    }
    return true
  }
  val onPressed by rememberUpdatedState<(String) -> Unit> { word ->
    when (word) {
      "tab" -> suggestionKey(Key.Tab, press = true)
      "right" -> suggestionKey(Key.DirectionRight, press = true)
      "escape" -> suggestionKey(Key.Escape, press = true)
    }
  }
  LaunchedEffect(Unit) { pressed.collect { onPressed(it) } }
  /** Takes a waiting message out of the queue and into the box, behind what is there. */
  fun editQueued(id: String) {
    // A message that went out in this very moment is simply not there to take. Not while a message is on its way
    // out of the box: what is put in now would go with it, unseen.
    if (sending) return
    val taken = model.editQueued(id) ?: return
    val merged = editedDraft(Draft(input.text.toString(), attachments), taken)
    show(merged.text)
    attachments = merged.attachments
    recall = Recall()
    scope.launch { facts = facts + model.facts(taken.attachments) }
  }
  // Enter approves the open request only when it cannot have been meant for anything else: see [enterApproves].
  var enterHeld by remember { mutableStateOf(false) }
  /**
   * When the box was last touched: a key in it, a change of its text, its chips or its review comments, a message
   * sent, the focus coming to it. On a clock that only goes forward.
   */
  LaunchedEffect(state.enter?.key, state.comments.size, attachments.size) { quietSince = monotonicMs() }
  LaunchedEffect(Unit) { snapshotFlow { input.text.toString() }.collect { quietSince = monotonicMs() } }
  /** ↑ and ↓ through the thread's earlier messages; false when the key is not for recall. */
  fun recallKey(up: Boolean): Boolean {
    val (place, text) = recallStep(recall, input.text.toString(), model.recall(), up) ?: return false
    recall = place
    show(text)
    return true
  }
  /** Sends the waiting message [id] now. One of the user's own shows the end of the conversation, as a send from the box does; one of another thread moves nothing. */
  fun sendWaiting(id: String) {
    val own = state.queued.firstOrNull { it.id == id }?.from == null
    if (model.sendNow(id) && own) onSent()
  }
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(S.s2)) {
    // A command of this thread that waits for something another thread holds, and what this thread was asked to release.
    ResourceLines(model.threadId) { id -> model.titleOf(id) }
    // Where the conversation goes on now goes before all that is said of the agent here.
    state.visit?.let { strip ->
      VisitStrip(strip) { link ->
        when (link) {
          VisitLinkWord.SHOW -> visit.show()
          VisitLinkWord.END -> visit.end()
          VisitLinkWord.AGAIN -> if (strip.locked) model.returnAgain() else visit.again()
          VisitLinkWord.NEW -> model.startNewAfterVisit()
        }
      }
    }
    // The install of the agent goes first: it is what the line of a failed start asked for.
    state.installLine?.takeIf { state.visit == null }?.let { line -> InstallStrip(line, onLink = model::installAction, onHide = model::hideInstall) }
    // Who answers next after a change of agent, and the way back.
    state.switchLine?.takeIf { state.installLine == null && state.visit == null }?.let { line ->
      val held by j3.agents.AGENT_GATE.holds.collectAsState()
      val refused by model.updates.refused.collectAsState()
      SwitchStrip(line, update = updatePress(line.update?.program, line.agentName, held[j3.agents.gateId(line.agentId)] ?: j3.agents.GateHeld(), refused[line.agentId]), canTry = state.mustPickAgain || line.queued != null || input.text.isNotBlank() || attachments.isNotEmpty() || state.comments.isNotEmpty() || state.quotes.isNotEmpty()) { link ->
        when (link) {
          SwitchLink.SIGN_IN -> model.signInNew()
          SwitchLink.TRY_AGAIN -> if (state.mustPickAgain) model.pickAgain() else line.queued?.let(::sendWaiting) ?: send()
          SwitchLink.BACK -> model.switchBack()
          SwitchLink.SETTINGS -> agents.setUp()
          SwitchLink.UPDATE -> line.update?.let { model.updates.press(it, model.threadId) }
          SwitchLink.INSTALL_AGENT -> agents.setUp()
          SwitchLink.INSTALL -> if (j3.agents.canInstallHere(j3.agents.gateId(line.agentId))) model.install(line.agentId) else j3.settings.installPage(line.agentId)?.let { com.intellij.ide.BrowserUtil.browse(it) }
          SwitchLink.HOW_TO_UPDATE -> j3.settings.installPage(line.agentId)?.let { com.intellij.ide.BrowserUtil.browse(it) }
        }
      }
    }
    // How an update of the agent stands, or that a new version is out: only when no other line speaks of the agent.
    val versionLine by model.versionLine.collectAsState()
    // The agent waits for the user to let it go on: this goes before a new version.
    state.continueStrip?.takeIf { state.visit == null }?.let { strip ->
      BoxStrip({ StripWarnDot() }, strip.words, listOf(StripLinkOf(strip.buttonLabel) { model.continueAgent() }))
    }
    versionLine?.takeIf { state.visit == null && state.installLine == null && state.switchLine == null && state.continueStrip == null }?.let { line ->
      VersionStrip(line, onLink = model::versionAction) {
        model.hideVersion(it)
        runCatching { boxFocus.requestFocus() }
      }
    }
    // What waits behind the running turn, over the box and not in it.
    // Not one of the thread before: what is folded and where the focus is belong to the thread.
    androidx.compose.runtime.key(model.threadId) {
      QueuePanel(
        state.queued, state.takesAnswers, state.running, ::sendWaiting, { editQueued(it) }, { model.removeQueued(it) },
        QueueSwitch(state.approvedForOther, state.opening, state.agentName) { model.sendToAgent(it, state.answers) },
        queueHead(state.queueHold, state.queueReason, state.approvedForOther, state.switchLine, state.agentName), QueueFold.of(model.threadId),
      ) { runCatching { boxFocus.requestFocus() } }
    }
    val planAvailable = planAvailable(state.shownModes, state.permissionMode)
    var boxFocused by remember { mutableStateOf(false) }
    // A pick that the newest list lacks, said before anything is sent (part 46).
    state.gonePick?.let { GoneLine(goneLine(it, state.agentName)) }
    // The skills `$` offers, over the box as their board draws them.
    if (skillMenu) SkillsMenu(skills.map { skillRow(it, state.usedSkills) }, selected, trigger?.query.orEmpty()) { pick(it) }
    // What the box holds stays with it while it is shut.
    if (state.visit?.locked == true) ShutBox()
    else j3.ui.kit.ComposerWell(
      modifier = Modifier.fillMaxWidth()
        .then(if (boxFocused) Modifier.border(KitSpace.stroke, boxOutline(boxFocused, Kit.colors), RoundedCornerShape(KitRadius.dp.card)) else Modifier),
      field = {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(S.s2)) {
          // Where the thread works can be chosen until its first message. After that the tab's info line says it.
          if (form) state.newThread?.takeIf { !it.locked }?.let { row ->
            WhereLine(
              row, cloning = clone != null, prompt = namedFrom(text, state.comments), onRetry = { model.readRowAgain() },
              onProject = { pick ->
                when (pick) {
                  is ProjectPick.Project -> model.setProject(pick.path)
                  is ProjectPick.Add -> addProject(pick.way)
                }
              },
              onWorktree = { model.setWorktree(it) }, onBase = { model.setBaseBranch(it) },
            )
          }
          if (state.comments.isNotEmpty()) {
            // Review comments made in diffs and editors; they go out with the next message.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalArrangement = Arrangement.spacedBy(S.s1)) {
              for (comment in state.comments) {
                Row(
                  Modifier.background(Kit.colors.border.copy(alpha = 0.35f), RoundedCornerShape(KitRadius.dp.panel)).padding(horizontal = S.s2, vertical = S.s0_5),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Text(commentChip(comment))
                  Text("  ✕", color = Kit.colors.inkMuted, modifier = Modifier.clickable { model.removeComment(comment.id) })
                }
              }
            }
            val count = state.comments.size
            Text("$count ${if (count == 1) "comment goes" else "comments go"} with your next message", color = Kit.colors.inkMuted)
          }
          // The pieces of other threads that wait here, as the board draws them: each a quoted block with its head and `×`.
          // They go with the next message, on the user's own send, and with no other.
          if (state.quotes.isNotEmpty()) {
            for (quote in state.quotes) QuotedBlock(quote) { model.removeQuote(quote.id) }
            Text(QUOTE_NOTE, color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.align(Alignment.End))
          }
          // A block that was taken out at the send: said here, where it stood, until the box is used again.
          state.quotesNote?.let { Text(it, color = Kit.colors.inkMuted, style = Kit.type.secondary) }
          if (attachments.isNotEmpty() || state.selection != null || state.pinned.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
              // What is selected in a file, left of what is attached: those that were pinned, then the live one, as they go.
              for (pinned in state.pinned) {
                SelectionChip(j3.ui.files.chipParts(pinned.path, pinned.startLine, pinned.endLine, pinned.textLines), j3.ui.files.PINNED_TIP, "Remove selection", pinned = true, onClick = null,
                              // The lines that are pinned, as they would go with a message: to another thread's box, through the list.
                              sendText = (j3.sessions.withSelections(listOf(pinned), "").takeIf { pinned.text != null })?.let { text -> { text } }) { model.unpinSelection(pinned.key) }
              }
              state.selection?.let { live ->
                SelectionChip(j3.ui.files.chipParts(live.path, live.startLine, live.endLine, live.sentLines), j3.ui.files.selectionTip(live.path, live.startLine, live.endLine, live.sentLines),
                              "Do not send this selection", pinned = false, onClick = showSelection,
                              // The lines as they are selected at the press, read off the UI thread: nothing is taken, and the selection stays live.
                              sendText = live.key.let { pressed -> { model.liveSelectionText(pressed) } }) { model.dismissSelection() }
              }
              // Each chip keeps its own state when one before it is taken out.
              for (attachment in attachments) androidx.compose.runtime.key(attachment.path) {
                AttachmentChip(attachment, facts[attachment.path], model) { attachments = attachments - attachment }
              }
            }
          }
          (refusal ?: state.notStarted)?.let { Text(it, color = Kit.colors.warning) }
          state.missingAgent?.let { missing ->
            Text("$missing. Add it again in Settings, or go on in a new thread.", color = Kit.colors.danger, maxLines = 2)
          }
          state.limit?.let { limit ->
            // Sending is not blocked: a message goes out, or queues, as usual.
            Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
              Text(limit.text, color = Kit.colors.warning, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
              if (limit.scheduled) {
                Text(state.continueLabel ?: "Will continue at reset", color = Kit.colors.inkMuted, maxLines = 1)
                Text("Cancel", color = Kit.colors.link, modifier = Modifier.clickable { model.cancelContinue() })
              }
              else if (limit.canContinueAtReset && state.takesAnswers) Text("Continue at reset", color = Kit.colors.link, modifier = Modifier.clickable { model.continueAtReset() })
              Text("Dismiss", color = Kit.colors.inkMuted, modifier = Modifier.clickable { model.dismissLimit() })
            }
          }
          if (menu && !skillTrigger) ComposerMenu(rows, selected, { pick(it) }, noteAtEnd = !fileTrigger, status = status)
          val withSelection = state.selection != null || state.pinned.isNotEmpty()
          // The suggested message stands in the place of the placeholder, in its ink, with the mark of its key at the right.
          val offered = suggesting.offered(text)
          val mark = suggesting.mark(text)
          androidx.compose.foundation.text.BasicTextField(
            state = input,
            enabled = state.missingAgent == null,
            // At the change itself: a change that is taken back before the next look at the box is one too.
            inputTransformation = {
              if (!asCharSequence().contentEquals(originalText)) {
                typedText.changed(originalText.toString(), asCharSequence().toString())
                // Also while nothing is offered yet: whoever writes needs no suggestion, in this window and in every other.
                if (!suggesting.over) model.suggestionsDone(suggesting.at)
                suggesting = suggesting.written()
              }
            },
            textStyle = Kit.type.chat.copy(color = Kit.colors.ink),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(Kit.colors.ink),
            decorator = { inner ->
              FlowRow(
                Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s2, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(S.s1),
              ) {
                Box(Modifier.weight(1f).widthIn(min = S.s8 * 4)) {
                  if (input.text.isEmpty()) {
                    if (offered != null) SuggestedMessage(offered, Kit.colors.inkMuted) { drawnOffer.text = offered }
                    else {
                      val hint = when {
                        state.quotes.isNotEmpty() -> QUOTE_PLACEHOLDER
                        form -> formPlaceholder(state.commands.isNotEmpty(), withSelection, state.skillsReader)
                        else -> boxPlaceholder(state, withSelection)
                      }
                      Text(hint, style = Kit.type.chat, color = Kit.colors.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                  }
                  inner()
                }
                if (mark != null) SuggestionMark(mark, taken = offered == null)
              }
            },
            // Before everything that takes the focus, so that it is asked while the caret is in the box.
            modifier = Modifier.addUndoRedoSemantics(input.undoState).provideData { set(PlatformDataKeys.PASTE_PROVIDER.name, pasteProvider) }
              .fillMaxWidth().heightIn(min = if (form) FORM_PROMPT_MIN.dp else Kit.px.chat.line.dp, max = (Kit.px.chat.line * 10).dp).focusRequester(boxFocus)
              // The focus coming to the box is a touch of it: a key held down elsewhere is not a press for a request here.
              .onFocusChanged {
                boxFocused = it.isFocused
                if (it.isFocused) quietSince = monotonicMs() else heldKey.letGo()
              }.onPreviewKeyEvent { event ->
              // A key held down after it picked from a menu repeats; the repeats are not for the box.
              if (heldKey.swallows(event.key, released = event.type == KeyEventType.KeyUp)) return@onPreviewKeyEvent true
              // Any other key is a touch of the box, at once: Enter just after it was not meant for a request.
              if (event.key != Key.Enter) quietSince = monotonicMs()
              if (menuKey(event)) return@onPreviewKeyEvent true
              // A suggested message: Tab takes it, and swaps it while it stands untouched; the right arrow takes it at an
              // empty prompt; Esc removes it. Each only where a suggestion shows: everywhere else the key is what it always is.
              if (!event.isShiftPressed && !event.isAltPressed && !event.isCtrlPressed && !event.isMetaPressed) {
                if (suggestionKey(event.key, press = event.type == KeyEventType.KeyDown)) {
                  // Once for a press: a key that is held down does not go round the suggestions.
                  if (event.type == KeyEventType.KeyDown) heldKey.take(event.key)
                  return@onPreviewKeyEvent true
                }
              }
              // ⇧Tab turns Plan on and off. With a menu open Tab picks, which was taken above.
              if (event.key == Key.Tab && event.isShiftPressed && shiftTabToggles(menu, planAvailable)) {
                // Once for a press: a key that is held down must not go in and out of plan mode.
                if (event.type == KeyEventType.KeyDown) {
                  heldKey.take(event.key)
                  model.togglePlan()
                }
                return@onPreviewKeyEvent true
              }
              // What Enter is for here: in the form a new line, and ⌘⏎ starts; in a started thread it sends ([enterDoes]).
              val enter = if (event.key == Key.Enter) enterDoes(form, command = (event.isMetaPressed || event.isCtrlPressed) && !event.isAltPressed, shift = event.isShiftPressed, running = state.running, canSteer = state.canSteer) else null
              // ⌘⏎ hands the message to the agent in the turn it is in, where the agent takes that.
              if (enter == EnterDoes.STEER) {
                if (event.type == KeyEventType.KeyDown) {
                  quietSince = monotonicMs()
                  send(steer = true)
                }
                return@onPreviewKeyEvent true
              }
              if (event.type == KeyEventType.KeyDown && event.key == Key.V && (event.isMetaPressed || event.isCtrlPressed) && !event.isAltPressed) {
                // Only where the platform's Paste action did not take the key first (see BoxPasteProvider). Files and
                // pictures become attachments; text goes into the box as usual, a long one with an offer under it.
                if (takePaste()) return@onPreviewKeyEvent true
              }
              val plain = !event.isShiftPressed && !event.isAltPressed && !event.isCtrlPressed && !event.isMetaPressed
              when {
                enter == EnterDoes.SEND -> {
                  if (event.type == KeyEventType.KeyUp) enterHeld = false
                  if (event.type == KeyEventType.KeyDown) {
                    val repeat = enterHeld
                    enterHeld = true
                    val approve = state.enter?.takeIf {
                      plain && enterApproves(input.text.isEmpty(), attachments.size + state.comments.size + state.quotes.size, menu, state.openRequests,
                                             enterQuietMs(monotonicMs(), approvalSeenSince(), quietSince), repeat)
                    }
                    // Every press counts as a touch of the box: a key that is held down, here or before the focus came, never gets through.
                    quietSince = monotonicMs()
                    // The view may be a moment behind the thread: the model looks again before it answers.
                    if (approve == null || !model.approveByEnter(approve)) send()
                  }
                  true
                }
                // ⌥↑ takes the message that was queued last back into the box.
                event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp && event.isAltPressed && !event.isShiftPressed && !event.isCtrlPressed && !event.isMetaPressed ->
                  newestQueued(state.queued)?.let { editQueued(it.id); true } ?: false
                plain && event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp -> recallKey(up = true)
                plain && event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown -> recallKey(up = false)
                else -> false
              }
            },
          )
        }
      },
      bar = {
        val controls = composerControls(state.running, text.isNotBlank() || attachments.isNotEmpty() || state.comments.isNotEmpty() || state.quotes.isNotEmpty(), state.canSend, state.canSteer, state.missingAgent != null)
        // One row of four things: Attach, space, the mode menu, the model picker, the round button. The row wraps in a narrow box,
        // and the round button stays in it. Stop and Steer come before the round button while a turn runs.
        // A review comment that waits is something to send, as a chip is.
        val startable = canStart(text, attachments.size + state.comments.size + state.quotes.size, state.canSend) && state.missingAgent == null
        if (form) {
          // For a dev run: what the form draws now.
          val heading = formHeading(state.firstSteps?.name ?: projectNameOf(state.newThread))
          val where = state.newThread?.let { whereRow(it, it.checkoutBranch, namedFrom(text, state.comments)) }
          val says = formPlaceholder(state.commands.isNotEmpty(), state.selection != null || state.pinned.isNotEmpty(), state.skillsReader)
          androidx.compose.runtime.SideEffect { FormSeen.at[model.threadId] = FormSeen.Said(heading, where, startable, text, boxFocused, says) }
        }
        val trailing: @Composable () -> Unit = {
          if (controls.stop) IconBox("Stop the turn (${commandKey(".")})", onClick = { model.stop() }, ink = Kit.colors.danger) { ink -> stopGlyph(ink) }
          controls.steer?.let { enabled ->
            val tip = queueWords.getString("steer.tip")
            QuietButton(tip, onClick = { send(steer = true) }, enabled = enabled, modifier = Modifier.semantics { contentDescription = tip }) {
              Text(queueWords.getString("steer.label"), maxLines = 1, softWrap = false, color = if (enabled) Kit.colors.ink else Kit.colors.inkSubtle)
            }
          }
          if (clone != null) {
            // The thread can start only when the folder is there: by itself then, when that was asked.
            if (clone.problem == null) {
              // Pressed only in the tab that owns the press: a press here, while another tab owns it, moves it here.
              val pressedHere = j3.projects.startPressedIn(clone, model.threadId)
              if (pressedHere) Text("Starts when the clone is done", color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 1, softWrap = false)
              SmallButton("Start after clone", "Start this thread by itself when the clone is done", pressed = pressedHere) {
                // What is in the box is what starts: it is written now, not half a second later.
                model.flushDraft(input.text.toString(), attachments)
                startAfterClone(!pressedHere)
              }
            }
          }
          else if (form) {
            StartButton(startable) { send() }
          }
          else when (controls.round) {
            RoundAction.SEND -> ComposerAction(RoundKind.Send, "Send (⏎)", controls.roundEnabled, onClick = { send() })
            RoundAction.QUEUE -> ComposerAction(RoundKind.Queue, "Queue: send when the turn ends (⏎)", controls.roundEnabled, onClick = { send() })
            RoundAction.STOP -> ComposerAction(RoundKind.Stop, "Stop the turn (${commandKey(".")})", controls.roundEnabled, onClick = { model.stop() })
          }
        }
        ComposerToolbar(
          attach = {
            if (chooseFiles != null) IconBox("Attach a file or picture", onClick = { attach(chooseFiles()) },
                                            enabled = state.missingAgent == null && clone == null) { plusGlyph(it) }
          },
          mode = { PermissionsButton(state, model) },
          model = {
            if (clone == null || clone.problem != null) {
              ModelPicker(state, model, pickerOpen, form = form, actions = agents, focus = pickerFocus) { pickerOpen = it }
            }
          },
          actions = trailing,
        )
      },
      dropWords = if (drops?.over == true || dropDrawn == "box:" + model.threadId) dropWord("box") else null,
    )
    // A press of Start that did not start the thread: why, and the way to press again. The prompt is back in the box.
    state.startProblem?.let { problem ->
      Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
        Text(problem, color = Kit.colors.warning, modifier = Modifier.weight(1f, fill = false))
        Text(TRY_AGAIN, color = Kit.colors.link, maxLines = 1, softWrap = false, modifier = Modifier.clickable { send() })
      }
    }
    // Under the box, only what says something now.
    for (note in composerNotes(state.permissionMode, state.queued.size, attachments.size)) {
      Text(note.text, color = if (note.warning) Kit.colors.warning else Kit.colors.inkMuted, style = Kit.type.secondary)
    }
  }
}

/** Each control keeps its natural width. A new line starts before a control that does not fit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ComposerToolbar(
  attach: @Composable () -> Unit,
  mode: @Composable () -> Unit,
  model: @Composable () -> Unit,
  actions: @Composable () -> Unit,
) {
  androidx.compose.ui.layout.Layout(
    content = {
      Box { attach() }
      Box { mode() }
      Box { model() }
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(S.s2, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(S.s1),
        itemVerticalAlignment = Alignment.CenterVertically,
      ) { actions() }
    },
    modifier = Modifier.fillMaxWidth(),
  ) { items, bounds ->
    val loose = bounds.copy(minWidth = 0, minHeight = 0)
    val controls = items.map { it.measure(loose) }
    val visible = controls.indices.filter { controls[it].width > 0 }
    val width = bounds.maxWidth
    val total = visible.sumOf { controls[it].width }
    val gap = if (total + (visible.size - 1) * S.s4.roundToPx() <= width) S.s4.roundToPx() else S.s2.roundToPx()
    val lines = mutableListOf<MutableList<Int>>()
    var used = 0
    for (index in visible) {
      val need = controls[index].width
      if (lines.isEmpty() || used + gap + need > width) {
        lines.add(mutableListOf())
        used = 0
      }
      lines.last().add(index)
      used += need + if (used == 0) 0 else gap
    }
    val heights = lines.map { line -> line.maxOf { controls[it].height } }
    val lineGap = S.s1.roundToPx()
    val height = heights.sum() + (lines.size - 1).coerceAtLeast(0) * lineGap
    layout(width, height.coerceIn(bounds.minHeight, bounds.maxHeight)) {
      var y = 0
      lines.forEachIndexed { i, line ->
        var right = width
        for (index in line.asReversed()) {
          val child = controls[index]
          val x = if (index == 0) 0 else right - child.width
          child.placeRelative(x, y + (heights[i] - child.height) / 2)
          right = x - gap
        }
        y += heights[i] + lineGap
      }
    }
  }
}

/**
 * How much the agent may do unasked, as plain text: the mode in force and an arrow, amber in Full access. Its popup
 * lists each mode with what it lets through, a warning in amber. A line that only says where the agent is cannot be picked.
 */
@Composable
private fun PermissionsButton(state: ChatState, model: ChatViewModel) {
  val amber = Kit.colors.warning
  val entries = permissionEntries(state.shownModes)
  val label = modeButtonLabel(entries, state.permissionMode)
  var open by remember { mutableStateOf(false) }
  var closedAt by remember { mutableStateOf(0L) }
  fun close() {
    closedAt = System.currentTimeMillis()
    open = false
  }
  Box {
    // No outline in either place: the value and a chevron, the list under it.
    QuietButton(permissionsTip(state.shownModes, state.permissionMode), onClick = { if (!open && System.currentTimeMillis() - closedAt > 250) open = true }) {
      Text(label, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
           color = if (state.permissionMode == j3.permissions.PermissionMode.FULL_ACCESS) amber else Kit.colors.ink)
      j3.ui.Chevron(Kit.colors.inkMuted)
    }
    if (!open) return@Box
    androidx.compose.ui.window.Popup(
      popupPositionProvider = PickerPosition, onDismissRequest = { close() }, properties = androidx.compose.ui.window.PopupProperties(focusable = true),
      onPreviewKeyEvent = { event -> if (event.key == Key.Escape) { if (event.type == KeyEventType.KeyDown) close(); true } else false },
    ) {
      j3.ui.CloseWhenAppLeft { close() }
      val shape = RoundedCornerShape(KitRadius.dp.popup)
      Column(
        Modifier.width(ComposerLimits.modes).clip(shape).background(Kit.colors.surfaceIsland)
          .border(KitSpace.stroke, Kit.colors.border, shape).verticalScroll(rememberScrollState()).padding(S.s1),
      ) {
        for ((index, entry) in entries.entries.withIndex()) {
          val on = index == entries.selected
          val mode = entry.mode
          // The mode in force has a tick at its row's end, and no ground: only the row under the pointer is filled.
          val hover = remember { MutableInteractionSource() }
          val over by hover.collectIsHoveredAsState()
          val ground = when {
            on -> Kit.colors.selection
            over && mode != null -> Kit.colors.surfaceControl
            else -> Color.Transparent
          }
          Row(
            Modifier.fillMaxWidth().background(ground, RoundedCornerShape(KitRadius.dp.control))
              .hoverable(hover).clickable(enabled = mode != null && !on) { mode?.let { model.selectPermissionMode(it) }; close() }.padding(horizontal = S.s2, vertical = S.s1),
            horizontalArrangement = Arrangement.spacedBy(S.s3), verticalAlignment = Alignment.CenterVertically,
          ) {
            Box(Modifier.size(S.s4), contentAlignment = Alignment.Center) {
              if (on) j3.ui.Tick(Kit.colors.ink)
            }
            Column(Modifier.weight(1f)) {
              Text(entry.label, color = if (mode == null) Kit.colors.inkMuted else Kit.colors.ink)
              if (mode != null) Text(mode.warning ?: mode.description, color = if (mode.warning != null) amber else Kit.colors.inkMuted, style = Kit.type.secondary)
              // A mode the agent has not said it has: greyed, with the reason.
              entry.note?.let { Text(it, color = Kit.colors.inkMuted, style = Kit.type.secondary) }
            }
          }
        }
      }
    }
  }
}

/** Milliseconds on a clock that only goes forward, whatever is done to the clock of the day. */
internal fun monotonicMs(): Long = System.nanoTime() / 1_000_000

private val queueWords by lazy { java.util.ResourceBundle.getBundle("messages.J3Chat") }

/**
 * Asks the composer of a thread to do something, from outside its composable. [text] replaces what is in the box;
 * [openPicker] opens the agent, model and effort picker.
 */
class ComposerRequest(
  val threadId: String, val text: String? = null, val openPicker: Boolean = false, val attach: List<Path> = emptyList(), val focus: Boolean = false,
  /** The button of the picker gets the focus. */
  val focusPicker: Boolean = false,
  /** Put into the box at the caret; what is in the box stays. */
  val insert: String? = null,
  /** A key pressed in the box, for a dev command that looks at a suggestion: `tab`, `right` or `escape`. */
  val key: String? = null,
  /** What left by itself as a message: the box is emptied only if it still holds exactly this ([boxAfterSent]). */
  val sent: Draft? = null,
  /** A prompt used before: the text of an empty box, or put in at the caret of a box that holds something. */
  val prompt: String? = null,
  /** A first message that did not start the thread: it goes back into the box ([backInBox]). */
  val back: Draft? = null,
  /** The view whose box [back] is for; null when that view is closed: then any box of the thread takes it. */
  val owner: Any? = null,
  /** The text that a rewind put into the box and that its Undo takes out again: only when the box still holds exactly this. Files in the box stay. */
  val unsay: String? = null,
  /** Files that were dropped for this box: mentions or attachments, as a drop on the box itself. */
  val drop: List<Path> = emptyList(),
  /** Put into the box at the caret, one after the other, as [insert]. The user saw them go: they wait for a box as long as j3 runs. */
  val words: List<String> = emptyList(),
)

/**
 * A suggested next message in the empty prompt: one line in the ink of the placeholder, cut when it is long, with
 * the whole of it under the pointer. Plain text: nothing of it is a link or a mark of Markdown. Room is left at the
 * right for the mark of its key.
 */
@Composable
private fun SuggestedMessage(text: String, ink: Color, onDrawn: () -> Unit = {}) {
  val drawn = suggestionDrawn(text)
  var cut by remember { mutableStateOf(false) }
  val words: @Composable () -> Unit = {
    Text(drawn, style = Kit.type.chat, color = ink, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, onTextLayout = { cut = it.hasVisualOverflow },
         modifier = Modifier.semantics { contentDescription = suggestionSpoken(text) }.drawBehind { onDrawn() })
  }
  // Also when only the width cuts it.
  KitTooltip(text, enabled = cut || drawn != text) { words() }
}

/** The mark of the key of a suggestion, as its board draws it: `Tab · 1 of 3` in a thin outline, 11 px. */
@Composable
private fun SuggestionMark(mark: String, taken: Boolean) {
  val shape = RoundedCornerShape(KitRadius.dp.control)
  KitTooltip(suggestionMarkTip(taken)) {
    Text(mark, color = Kit.colors.inkMuted, style = Kit.type.badge, maxLines = 1, softWrap = false,
         modifier = Modifier.padding(top = S.s1, end = S.s0_5).border(KitSpace.stroke, Kit.colors.borderStrong, shape).padding(horizontal = S.s1_5))
  }
}

/** What the box has on the screen as its suggestion: a key takes that and nothing else. Kept outside the snapshot. */
private class DrawnOffer { var text: String? = null }

/** What the suggestions of a box are of before it was told of any turn. */
private val NO_TURN_YET = Any()

private const val REFUSAL_SHOWN_MS = 6_000L

/** The link beside something that failed and can be done again. */
const val TRY_AGAIN = "Try again"

/** The least height of the prompt of the form: four rows. */
private const val FORM_PROMPT_MIN = 86

/** For dev commands: the names of the chips that each thread's box shows, by thread. */
internal object ComposerDev {
  val chips = java.util.concurrent.ConcurrentHashMap<String, List<String>>()
}

object ComposerRequests {
  private val _requests = MutableSharedFlow<ComposerRequest>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  val requests: SharedFlow<ComposerRequest> = _requests

  /** Puts [text] in the box as if it had been typed, the caret after it. */
  fun type(threadId: String, text: String) {
    _requests.tryEmit(ComposerRequest(threadId, text))
  }

  /** Takes [text], which [type] put into the box, out again. A box that the user changed since stays as it is. */
  fun unsay(threadId: String, text: String) {
    _requests.tryEmit(ComposerRequest(threadId, unsay = text))
  }

  /** [sent] left as a message without a press of Send: the box is emptied if it still holds it, and left alone if the user typed on. */
  fun clearSent(threadId: String, sent: Draft) {
    _requests.tryEmit(ComposerRequest(threadId, sent = sent))
  }

  /** Presses [key] in the box as the keyboard would, for what it means to a suggested message: `tab`, `right` or `escape`. Nothing is sent. */
  fun press(threadId: String, key: String) {
    _requests.tryEmit(ComposerRequest(threadId, key = key))
  }

  /** Puts [text] into the box at the caret and keeps what is there. Nothing is sent. */
  fun insert(threadId: String, text: String) {
    _requests.tryEmit(ComposerRequest(threadId, insert = text))
  }

  /** What was asked of a box whose tab was not on screen, by thread, and when: the box takes it when it is drawn. */
  private val left = java.util.concurrent.ConcurrentHashMap<String, Pair<ComposerRequest, Long>>()

  /** How long words wait for a box to be drawn. A tab that did not come to the front in that time does not get them later. */
  const val LEFT_FOR_MS = 10_000L

  /**
   * Puts [text] into the box at the caret and the caret into the box, also when the tab of the thread is only on
   * its way to the front: a box that is not drawn yet takes it when it is. Nothing is sent.
   */
  fun insertWhenShown(threadId: String, text: String, nowMs: Long = System.currentTimeMillis()) {
    // Files that wait for the box stay.
    left.compute(threadId) { _, old -> ComposerRequest(threadId, insert = text, focus = true, drop = waiting(old, nowMs)?.drop.orEmpty()) to nowMs }
    // A box that is on screen takes it now.
    _requests.tryEmit(ComposerRequest(threadId))
  }

  /** Gives the focus to the button of the picker in the box of [threadId]. */
  fun focusPicker(threadId: String) {
    _requests.tryEmit(ComposerRequest(threadId, focusPicker = true))
  }

  /** Puts the caret into the box of [threadId], also when its tab is only on its way to the front. Nothing is typed and nothing is sent. */
  fun focusWhenShown(threadId: String, nowMs: Long = System.currentTimeMillis()) {
    // Words that wait for the box stay.
    left.compute(threadId) { _, old -> waiting(old, nowMs).let { ComposerRequest(threadId, insert = it?.insert, focus = true, drop = it?.drop.orEmpty()) } to nowMs }
    _requests.tryEmit(ComposerRequest(threadId))
  }

  /**
   * Leaves [files] that were dropped for the box of [threadId], also when its tab is only on its way to the front.
   * They go into the box as a drop on it, beside what waits for it already. Nothing is sent.
   */
  fun dropWhenShown(threadId: String, files: List<Path>, nowMs: Long = System.currentTimeMillis()) {
    left.compute(threadId) { _, old ->
      waiting(old, nowMs).let { ComposerRequest(threadId, insert = it?.insert, focus = true, drop = (it?.drop.orEmpty() + files).distinct()) } to nowMs
    }
    _requests.tryEmit(ComposerRequest(threadId))
  }

  private fun waiting(old: Pair<ComposerRequest, Long>?, nowMs: Long): ComposerRequest? = old?.takeIf { nowMs - it.second in 0..LEFT_FOR_MS }?.first

  /** Dropped files whose box went away before it had them, by thread. The user saw them land: they wait as long as j3 runs. */
  private val kept = java.util.concurrent.ConcurrentHashMap<String, List<Path>>()

  /** Keeps [files] for the next box of [threadId]. A box that is on screen takes them now. */
  fun keepDropped(threadId: String, files: List<Path>) {
    if (files.isEmpty()) return
    kept.merge(threadId, files) { old, new -> (old + new).distinct() }
    _requests.tryEmit(ComposerRequest(threadId))
  }

  /** Links of a page for the box of a thread, by thread: as [kept]. */
  private val keptWords = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

  /** Keeps [text] for the box of [threadId], where it goes to the caret beside what waits already. A box that is on screen takes it now. Nothing is sent. */
  fun keepWords(threadId: String, text: String) {
    keptWords.merge(threadId, listOf(text)) { old, new -> old + new }
    _requests.tryEmit(ComposerRequest(threadId))
  }

  /** What was left for the box of [threadId], once: null after it was taken, and for what was left more than [LEFT_FOR_MS] ago. Files that were [kept] and words that were [keptWords] are always there. */
  fun takeLeft(threadId: String, nowMs: Long = System.currentTimeMillis()): ComposerRequest? {
    val fresh = left.remove(threadId)?.takeIf { (_, at) -> nowMs - at in 0..LEFT_FOR_MS }?.first
    val files = kept.remove(threadId).orEmpty()
    val words = keptWords.remove(threadId).orEmpty()
    if (files.isEmpty() && words.isEmpty()) return fresh
    return ComposerRequest(threadId, insert = fresh?.insert, focus = fresh?.focus == true, drop = (files + fresh?.drop.orEmpty()).distinct(), words = words)
  }

  /** Puts the prompt [text] in the box: as its text when it is empty, at the caret otherwise. Nothing is sent. */
  fun prompt(threadId: String, text: String) {
    _requests.tryEmit(ComposerRequest(threadId, prompt = text))
  }

  /** A first message [back] did not start its thread: the box takes it back ([backInBox]). */
  fun back(threadId: String, back: Draft, owner: Any? = null) {
    _requests.tryEmit(ComposerRequest(threadId, back = back, owner = owner))
  }

  /** Attaches [files] as if the user had picked them. */
  fun attach(threadId: String, files: List<Path>) {
    _requests.tryEmit(ComposerRequest(threadId, attach = files))
  }

  /** Puts the caret in the box. */
  fun focus(threadId: String) {
    _requests.tryEmit(ComposerRequest(threadId, focus = true))
  }

  /** Opens the agent, model and effort picker. */
  fun openPicker(threadId: String) {
    _requests.tryEmit(ComposerRequest(threadId, openPicker = true))
  }
}

/** Lines of a file that go with the next message: the file and the lines, what that means under the pointer, and a cross. */
@Composable
private fun SelectionChip(
  parts: j3.ui.files.ChipParts, tip: String, removeTip: String, pinned: Boolean, onClick: (() -> Unit)?,
  /** The lines as they go to another thread, read when one of the two marks is pressed; null from it for nothing to send. May read a file: called off the UI thread. */
  sendText: (() -> String?)? = null,
  onRemove: () -> Unit,
) {
  val sendTo = LocalSendTo.current
  val presses = androidx.compose.runtime.rememberCoroutineScope()
  val dim = Kit.colors.inkMuted
  val link = Kit.colors.link
  val shape = RoundedCornerShape(KitRadius.dp.card)
  Row(
    Modifier.widthIn(max = ComposerLimits.selection).background(Kit.colors.surfaceIsland, shape).border(KitSpace.stroke, Kit.colors.borderStrong, shape)
      .padding(horizontal = S.s2, vertical = S.s1),
    horizontalArrangement = Arrangement.spacedBy(S.s1), verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.weight(1f, fill = false)) {
      KitTooltip(tip) {
        Row(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick), horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalAlignment = Alignment.CenterVertically) {
          // A pinned one has the pin, in the colour of a link; the live one the lines of a file.
          androidx.compose.foundation.Canvas(Modifier.size(S.s4)) { if (pinned) pinGlyph(link) else selectionGlyph(dim) }
          Text(parts.name, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
          Text(parts.lines, color = dim, maxLines = 1)
          // Too long to go whole: what of it goes, as a warning.
          parts.note?.let { Text(it, color = Kit.colors.warning, maxLines = 1) }
        }
      }
    }
    // A selection that is kept can go to another thread: the list opens, and nothing is sent.
    if (sendText != null && sendTo != null) for ((mark, words, ask) in listOf(Triple("→", SEND_TO_THREAD, false), Triple("?", ASK_ANOTHER_THREAD, true))) {
      KitTooltip(words) {
        Text(mark, color = dim, style = Kit.type.secondary, modifier = Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button) {
          presses.launch { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { sendText() }?.let { sendTo(it, null, ask) } }
        }.padding(horizontal = S.s0_5))
      }
    }
    IconBox(removeTip, onClick = onRemove, size = S.s4, ink = dim) { ink -> crossGlyph(ink) }
  }
}

/**
 * An attachment in the box: a picture with a small picture of it, a pasted text with its first line and a way to
 * read all of it, any other file with its name and size. Each can be taken out again.
 */
@Composable
private fun AttachmentChip(attachment: Attachment, facts: AttachmentFacts?, model: ChatViewModel, onRemove: () -> Unit) {
  val pasted = isPasted(attachment, model.attachmentsFolder)
  // A file that lies outside j3's folder was not copied into the thread: the chip says so.
  val copied = remember(attachment.path) { inJ3Folder(attachment.path) }
  val chip = attachmentChip(attachment, facts, pasted, copied)
  val picture = attachment.kind == j3.agents.AttachmentKind.IMAGE
  val text = pasted && !picture
  val dim = Kit.colors.inkMuted
  val shape = RoundedCornerShape(KitRadius.dp.popup)
  var viewing by remember(attachment.path) { mutableStateOf(false) }
  Row(
    Modifier.dragAttachment(attachment.path).widthIn(max = ComposerLimits.attachment).background(Kit.colors.surfaceIsland, shape).border(KitSpace.stroke, Kit.colors.border, shape)
      .padding(start = if (picture) S.s1 else S.s2, top = S.s1, end = S.s1, bottom = S.s1),
    horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically,
  ) {
    if (picture) {
      val small by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, attachment.path) {
        value = model.thumbnail(attachment, THUMB_WIDTH * 2, THUMB_HEIGHT * 2)?.toComposeImageBitmap()
      }
      Box(Modifier.size(THUMB_WIDTH.dp, THUMB_HEIGHT.dp).clip(RoundedCornerShape(KitRadius.dp.control)).background(Kit.colors.surfaceControl), contentAlignment = Alignment.Center) {
        // The picture of "a picture" until the file is read, and for one that cannot be read.
        small?.let { androidx.compose.foundation.Image(it, contentDescription = "${chip.title} preview", modifier = Modifier.size(THUMB_WIDTH.dp, THUMB_HEIGHT.dp)) }
          ?: androidx.compose.foundation.Canvas(Modifier.size(S.s4)) { pictureGlyph(dim) }
      }
    }
    else androidx.compose.foundation.Canvas(Modifier.size(S.s4)) { if (text) linesGlyph(dim) else fileGlyph(dim) }
    Column(Modifier.weight(1f, fill = false)) {
      Text(chip.title, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
      if (chip.detail.isNotEmpty()) {
        Text(chip.detail, color = dim, style = Kit.type.secondary, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
             fontFamily = if (text) androidx.compose.ui.text.font.FontFamily.Monospace else null)
      }
    }
    if (text) IconBox("View pasted text", onClick = { viewing = true }, size = S.s6) { ink -> eyeGlyph(ink) }
    IconBox(if (picture) "Remove image" else if (text) "Remove pasted text" else "Remove file", onClick = onRemove, size = S.s6) { ink -> crossGlyph(ink) }
    if (viewing) PastedTextPopup(attachment, model) { viewing = false }
  }
}

private const val PREVIEW_LINES = 300
private const val PREVIEW_CHARS = 40_000
private const val THUMB_WIDTH = 48
private const val THUMB_HEIGHT = 34

/** The whole of a pasted text, to read and to copy. Nothing in it can be changed. */
@Composable
private fun PastedTextPopup(attachment: Attachment, model: ChatViewModel, onClose: () -> Unit) {
  // Null while it is read; then the text, or the word that it is gone.
  val read by androidx.compose.runtime.produceState<Pair<Boolean, PastedRead?>>(false to null, attachment.path) { value = true to model.pastedText(attachment) }
  androidx.compose.ui.window.Popup(
    alignment = Alignment.BottomStart, onDismissRequest = onClose, properties = androidx.compose.ui.window.PopupProperties(focusable = true),
    onPreviewKeyEvent = { event -> if (event.key == Key.Escape) { if (event.type == KeyEventType.KeyDown) onClose(); true } else false },
  ) {
    j3.ui.CloseWhenAppLeft(onClose)
    val shape = RoundedCornerShape(KitRadius.dp.popup)
    Column(
      Modifier.widthIn(min = ComposerLimits.previewMin, max = ComposerLimits.previewMax).background(Kit.colors.surfaceIsland, shape).border(KitSpace.stroke, Kit.colors.border, shape).padding(S.s3),
      verticalArrangement = Arrangement.spacedBy(S.s2),
    ) {
      val text = read.second
      // What is drawn at once is the start of the text: a long one is not laid out whole. Copy takes all that was read.
      val shown = remember(text) { text?.let { previewOf(it.text, PREVIEW_LINES, PREVIEW_CHARS) } }
      when {
        !read.first -> Text("Reading…", color = Kit.colors.inkMuted)
        text == null || shown == null -> Text("The file is no longer there.", color = Kit.colors.inkMuted)
        else -> {
          androidx.compose.foundation.text.selection.SelectionContainer {
            Text(shown.text, style = Kit.type.code,
                 modifier = Modifier.heightIn(max = ComposerLimits.previewHeight).verticalScroll(androidx.compose.foundation.rememberScrollState()).horizontalScroll(androidx.compose.foundation.rememberScrollState()))
          }
          if (shown.cut || !text.whole) {
            Text(if (text.whole) "The start of the text is shown. Copy takes all of it." else "The start of the text is shown. Copy takes its first 2 MB: the file has all of it.", color = Kit.colors.inkMuted, style = Kit.type.secondary)
          }
        }
      }
      Row(horizontalArrangement = Arrangement.spacedBy(S.s2)) {
        if (text != null) PillButton("Copy", primary = false, tip = null) { copyToClipboard(text.text) }
        PillButton("Close", primary = false, tip = null, onClick = onClose)
      }
    }
  }
}
