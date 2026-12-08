package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import j3.sessions.SendTarget
import j3.sessions.ThreadQuote
import j3.sessions.quoteHead
import j3.ui.J3Palette
import j3.ui.shadeColor
import org.jetbrains.jewel.ui.component.Text

/** What the two links are called, on a message, a card of a result, a check and a document. */
const val SEND_TO_THREAD = "Send to thread…"
const val ASK_ANOTHER_THREAD = "Ask another thread…"

/** What the empty box says while a quoted block waits in it, and the line that stands with the block. */
const val QUOTE_PLACEHOLDER = "Add your own words, or send as it is"
const val QUOTE_NOTE = "Nothing is sent until you press send"

/** What is said when the thread that was chosen did not take the block. */
const val QUOTE_NOT_TAKEN = "Nothing was put into that thread's message box: it holds ${j3.sessions.QUOTES_IN_BOX} quoted blocks already, or the thread is not open in this project any more."

/** The head of the list of threads: `Send to thread · sintick-platform`, `Ask another thread · sintick-platform`; the words alone for a thread with no project. */
fun sendListTitle(ask: Boolean, project: String?): String = (if (ask) "Ask another thread" else "Send to thread") + if (project.isNullOrBlank()) "" else " · $project"

/** A row of the list as it is written: the title, and after it what the thread does. */
fun sendRowText(target: SendTarget): String = if (target.note.isEmpty()) target.title else "${target.title}   ${target.note}"

/**
 * Opens the list of threads for a piece of the thread in this tab: given the text, the key of the item it stands
 * at (for its turn), and whether an answer is asked for. Null where there is no window to open a list in.
 */
val LocalSendTo = staticCompositionLocalOf<((text: String, itemKey: String?, ask: Boolean) -> Unit)?> { null }

/** What the More menu of a message lists: the ways to hand it on that are not the one button [SEND_TIP]. */
fun moreEntries(): List<String> = listOf(ASK_ANOTHER_THREAD)

const val SEND_TIP = "Send to a thread"
const val MORE_TIP = "More"

/**
 * The buttons "Send to a thread" and "More" of a message, as icons 28 by 28 ([IconBox]). The first opens the list of
 * threads as [SEND_TO_THREAD] did; the menu of the second holds [ASK_ANOTHER_THREAD], which opens it as before.
 * Drawn only where a list can open. Neither sends anything.
 */
@Composable
internal fun SendButtons(text: String, itemKey: String?, size: androidx.compose.ui.unit.Dp = 28.dp) {
  val send = LocalSendTo.current ?: return
  if (text.isBlank()) return
  DisableSelection {
    IconBox(SEND_TIP, onClick = { send(text, itemKey, false) }, size = size) { forwardGlyph(it) }
    // Where the button is, in the window of the panel that has the keyboard: the menu opens under it, for a press with the keyboard too.
    var bounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    IconBox(MORE_TIP, onClick = { showMoreMenu(bounds, density) { send(text, itemKey, true) } }, modifier = Modifier.onGloballyPositioned { bounds = it.boundsInRoot() }, size = size) { moreGlyph(it) }
  }
}

/** Opens the menu [moreEntries] under the button at [bounds] (in pixels of the panel that has the keyboard, at [density]); its entry runs [ask]. On the UI thread. */
private fun showMoreMenu(bounds: androidx.compose.ui.geometry.Rect?, density: Float, ask: () -> Unit) {
  val frame = com.intellij.openapi.wm.WindowManager.getInstance().findVisibleFrame() ?: return
  val host = com.intellij.openapi.wm.IdeFocusManager.getGlobalInstance().focusOwner?.takeIf { it.isShowing }
  val group = DefaultActionGroup()
  for (entry in moreEntries()) {
    group.add(object : DumbAwareAction(entry) {
      override fun getActionUpdateThread() = ActionUpdateThread.EDT
      override fun actionPerformed(e: AnActionEvent) = ask()
    })
  }
  val popup = j3.ui.selectPopup(null, group, com.intellij.ide.DataManager.getInstance().getDataContext(frame.rootPane))
  if (host != null && bounds != null) {
    popup.show(com.intellij.ui.awt.RelativePoint(host, java.awt.Point((bounds.left / density).toInt(), (bounds.bottom / density).toInt())))
  }
  else popup.showInCenterOf(frame.rootPane)
}

/** The two quiet links beside `Copy`: [SEND_TO_THREAD] and [ASK_ANOTHER_THREAD]. Drawn only where a list can open. Each opens a list; neither sends anything. */
@Composable
internal fun SendLinks(text: String, itemKey: String?) {
  val send = LocalSendTo.current ?: return
  if (text.isBlank()) return
  val dim = shadeColor(J3Palette.dim)
  DisableSelection {
    Text(SEND_TO_THREAD, color = dim, fontSize = 12.sp, maxLines = 1, softWrap = false, modifier = Modifier.clickable(role = Role.Button) { send(text, itemKey, false) })
    Text(ASK_ANOTHER_THREAD, color = dim, fontSize = 12.sp, maxLines = 1, softWrap = false, modifier = Modifier.clickable(role = Role.Button) { send(text, itemKey, true) })
  }
}

/**
 * A quoted block in the message box, as the board `SendToThread` draws it: a line of 2 px at its left, its own
 * ground, corners of 6 at the right, 8 by 10 around; the head `From “title” · turn 3` with `×`, and the piece under
 * it, a few lines of it. It is not sent until the user sends the message.
 */
@Composable
internal fun QuotedBlock(quote: ThreadQuote, onRemove: () -> Unit) {
  val dim = shadeColor(J3Palette.dim)
  val rail = shadeColor(J3Palette.strongLine)
  val shape = RoundedCornerShape(topStart = 0.dp, bottomStart = 0.dp, topEnd = 6.dp, bottomEnd = 6.dp)
  Column(
    Modifier.fillMaxWidth().clip(shape).background(shadeColor(J3Palette.quoteGround)).drawBehind { drawLine(rail, Offset(1.dp.toPx(), 0f), Offset(1.dp.toPx(), size.height), 2.dp.toPx()) }
      .padding(horizontal = 10.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Text((if (quote.ask) "Question · " else "") + quoteHead(quote.title, quote.turn, quote.plain), color = dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      org.jetbrains.jewel.ui.component.Tooltip(tooltip = { Text("Remove the quoted block") }) {
        Text("×", color = dim, fontSize = 12.sp, modifier = Modifier.clickable(role = Role.Button, onClick = onRemove).padding(horizontal = 4.dp))
      }
    }
    Text(plain(quote.text, QUOTE_DRAWN, oneLine = false), color = shadeColor(J3Palette.soft), maxLines = 6, overflow = TextOverflow.Ellipsis)
  }
}

private const val QUOTE_DRAWN = 2_000

/**
 * The thread a piece is sent from, for the list of threads: what [ChatViewModel] answers for its own thread, for a
 * place that has no tab's model at hand (the Details window). All but [threadId] ask the disk: not for the UI thread.
 */
internal class SendFrom(
  val threadId: String,
  private val store: j3.threads.ThreadStore = j3.sessions.ThreadSessions.getInstance().store,
  private val quotes: j3.sessions.ThreadQuotes = j3.sessions.ThreadQuotes.shared,
  private val model: ChatViewModel? = null,
) {
  constructor(model: ChatViewModel) : this(model.threadId, model = model)

  fun targets(): List<j3.sessions.SendTarget> = model?.sendTargets() ?: store.get(threadId)?.let { j3.sessions.sendTargets(store.list(), it) }.orEmpty()
  fun project(): String? = if (model != null) model.projectOfThread() else store.get(threadId)?.projectPath?.takeIf { !j3.threads.Scratch.isScratch(it) }
  fun projectName(): String? = project()?.trimEnd('/')?.substringAfterLast('/')
  fun sendTo(target: String, text: String, itemKey: String?, ask: Boolean): Boolean =
    model?.sendTo(target, text, itemKey, ask) ?: j3.sessions.sendPiece(store, quotes, threadId, target, text, itemKey, ask)
}

internal fun showSendPopup(project: Project, model: ChatViewModel, text: String, itemKey: String?, ask: Boolean) = showSendPopup(project, SendFrom(model), text, itemKey, ask)

/**
 * The list of [SEND_TO_THREAD] for the piece [text] of the thread [from], where the pointer is: the open
 * threads of the same project, this one marked, and `New thread…`. Choosing one puts the piece into that thread's
 * message box as a quoted block and brings its tab forward; a new thread is made with the block in its box before
 * its tab is drawn. Nothing is sent. The list opens only while the tab of [from] is still the one in front: it was
 * asked for there, and the threads are read off the UI thread meanwhile. On the UI thread.
 */
internal fun showSendPopup(
  project: Project, from: SendFrom, text: String, itemKey: String?, ask: Boolean,
  /** Whether the place the press was made in still shows the thread, asked when the list is ready; null for a tab of the thread: its tab is still in front. */
  stillShown: (() -> Boolean)? = null,
) {
  val threads = project.service<j3.ui.ThreadsController>()
  val pointer = java.awt.MouseInfo.getPointerInfo()?.location
  val ui = com.intellij.openapi.application.ApplicationManager.getApplication()
  fun said(added: Boolean, target: String) {
    if (project.isDisposed) return
    if (added) threads.actions.open(target)
    else com.intellij.openapi.ui.popup.JBPopupFactory.getInstance().createMessage(QUOTE_NOT_TAKEN).showInFocusCenter()
  }
  fun put(target: String) {
    // The box is filled off the UI thread, which asks the disk about the two threads; the tab comes forward on it.
    ui.executeOnPooledThread {
      val added = from.sendTo(target, text, itemKey, ask)
      ui.invokeLater { said(added, target) }
    }
  }
  // The threads are listed off the UI thread: whether a thread has a project is asked of the disk.
  ui.executeOnPooledThread {
    val targets = from.targets()
    val title = sendListTitle(ask, from.projectName())
    val place = from.project() ?: j3.ui.SCRATCH_PROJECT
    ui.invokeLater {
      // The user went on to another tab while the threads were read: a list about a thread that is not in front is not opened.
      if (project.isDisposed || !(stillShown?.invoke() ?: j3.sessions.sendListOpens(threads.visibleId(), from.threadId))) return@invokeLater
      val frame = com.intellij.openapi.wm.WindowManager.getInstance().getFrame(project) ?: return@invokeLater
      val group = DefaultActionGroup()
      for (target in targets) {
        if (target.threadId == null) group.addSeparator()
        group.add(object : DumbAwareAction(sendRowText(target)) {
          override fun getActionUpdateThread() = ActionUpdateThread.EDT
          override fun actionPerformed(e: AnActionEvent) {
            val id = target.threadId
            // A new thread beside this one: in its project, or with none when this one has none. Never "where the last thread was".
            // Its box has the block before its tab is drawn: the block is put there where the thread is made, off the UI thread.
            if (id != null) put(id)
            else {
              val added = java.util.concurrent.atomic.AtomicBoolean()
              threads.newThreadIn(place, made = { made -> added.set(from.sendTo(made, text, itemKey, ask)) }) { made -> if (!added.get()) said(false, made) }
            }
          }
        })
      }
      val popup = j3.ui.selectPopup(title, group, com.intellij.ide.DataManager.getInstance().getDataContext(frame.rootPane))
      if (pointer != null) popup.showInScreenCoordinates(frame.rootPane, pointer) else popup.showInCenterOf(frame.rootPane)
    }
  }
}

/**
 * The answer of another thread, offered back, as the board `SendToThread` draws it: 10 by 12 around, a line of
 * 1 px with corners of 8; who answered what, the turn dim, `Send answer back` and `Dismiss`; under them what the
 * first does. An offer that was used or dismissed is one quiet line.
 */
@Composable
internal fun AnswerOfferCard(offer: j3.threads.TranscriptItem.AnswerOffer, onBack: () -> Unit, onDismiss: () -> Unit, notSaved: Boolean = false) {
  val dim = shadeColor(J3Palette.dim)
  j3.sessions.offerOutcome(offer)?.let { said ->
    Text(said, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    return
  }
  val (words, turn) = j3.sessions.offerWords(offer)
  val shape = RoundedCornerShape(8.dp)
  val button = RoundedCornerShape(6.dp)
  DisableSelection {
    Column(Modifier.fillMaxWidth().border(1.dp, shadeColor(J3Palette.line), shape).padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(androidx.compose.ui.text.buildAnnotatedString {
          append(words)
          pushStyle(androidx.compose.ui.text.SpanStyle(color = dim))
          append(turn)
          pop()
        }, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        for ((label, press) in listOf("Send answer back" to onBack, "Dismiss" to onDismiss)) {
          Text(label, maxLines = 1, softWrap = false,
               modifier = Modifier.clip(button).border(1.dp, shadeColor(J3Palette.strongLine), button).clickable(role = Role.Button, onClick = press).padding(horizontal = 10.dp, vertical = 2.dp))
        }
      }
      Text(j3.sessions.offerNote(offer), color = dim, fontSize = 12.sp)
      // The press was not written: the offer is open as before, and says so.
      if (notSaved) Text(j3.sessions.OFFER_NOT_SAVED, color = shadeColor(J3Palette.ranFailed), fontSize = 12.sp)
    }
  }
}
