package j3.ui.chat

import j3.threads.J3Thread
import j3.threads.Scratch
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.threads.cutIsLast
import j3.threads.visibleItems
import j3.ui.kit.KitSpace

/** What going back to before one of the user's messages would do, for the dialog that asks. */
data class RewindOffer(
  /** The turns after the message's own that go with it. */
  val laterTurns: Int,
  val canRestoreFiles: Boolean,
  /** Why the files cannot be put back; null when they can. */
  val whyNot: String?,
  /** The files that differ from the snapshot before the message. 0 when that is not known. */
  val changedFiles: Int,
  /** Some of what is kept was said in the terminal (#30). */
  val terminal: Boolean = false,
)

/**
 * The offer for the message [messageKey] of [thread], whose whole transcript is [items]. [changedFiles] is how many
 * files differ from the snapshot before the message; null when that snapshot is not kept or cannot be read.
 * Null when there is nothing to offer: a turn runs, or the message is hidden by a cut, was steered into a turn, or
 * is not a message of the user's.
 */
fun rewindOffer(
  thread: J3Thread, items: List<TranscriptItem>, messageKey: String, changedFiles: Int?,
  /** Whether the thread has no project. Asked of the file system by default: then not for the UI thread. */
  scratch: Boolean = Scratch.isScratch(thread.projectPath),
): RewindOffer? {
  if (thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING) return null
  val shown = visibleItems(items)
  val at = shown.indexOfFirst { it.key == messageKey }
  val message = shown.getOrNull(at) as? TranscriptItem.UserMessage ?: return null
  // A steered message is in the middle of a turn, and a turn goes as a whole. One that went with others at the start takes them along.
  if (message.steer && !message.joined) return null
  val later = shown.drop(at + 1).count { startsTurn(it) }
  val whyNot = when {
    scratch -> "Not for a thread without a project: it has no snapshots"
    thread.worktreePath == null && thread.baseCommit == null -> "This thread's folder is not a git repository, so it has no snapshots"
    // In the project folder the user's own work lies beside the agent's: a restore would take both back.
    thread.worktreePath == null -> "Only for threads that work in their own worktree"
    message.checkpoint == null -> "This message has no snapshot"
    changedFiles == null -> "The snapshot for this message is no longer kept"
    else -> null
  }
  return RewindOffer(later, whyNot == null, whyNot, if (whyNot == null) changedFiles ?: 0 else 0, terminal = shown.take(at).any { it is TranscriptItem.Visit })
}

/** The texts of the dialog that asks before going back. */
data class RewindDialog(val title: String, val body: String, val keepNote: String, val restoreNote: String, val restoreEnabled: Boolean)

fun rewindDialog(offer: RewindOffer): RewindDialog {
  val removed = when (offer.laterTurns) {
    0 -> "The agent's answer to it is removed from the conversation."
    1 -> "1 later turn is removed from the conversation."
    else -> "${offer.laterTurns} later turns are removed from the conversation."
  }
  val files = when {
    !offer.canRestoreFiles -> (offer.whyNot ?: "The files cannot be put back").trimEnd('.') + "."
    offer.changedFiles == 0 -> "The files are as they were before this message: there is nothing to put back."
    else -> (if (offer.changedFiles == 1) "1 file returns to how it was before this message." else "${offer.changedFiles} files return to how they were before this message.") +
            " What is undone is kept as a snapshot and can be restored. Only files in the thread's folder go back: nothing the agent ran, committed or pushed is undone."
  }
  return RewindDialog(
    title = "Go back to before this message?",
    body = "The conversation is cut back to this point and the message returns to the box for editing. $removed " +
           "The agent starts a new session and is given the conversation that is kept as text." +
           (if (offer.terminal) " ${visitWord("rewind.terminal")}" else ""),
    keepNote = "Only the conversation goes back.",
    restoreNote = files,
    restoreEnabled = offer.canRestoreFiles && offer.changedFiles > 0,
  )
}

/** The line the conversation shows where it was cut. */
data class CutLine(val text: String, val canUndo: Boolean)

/** The line for [cut] in the whole transcript [items]. Undo is offered while nothing came after the cut and no turn runs. */
fun cutLine(items: List<TranscriptItem>, cut: TranscriptItem.Cut, running: Boolean): CutLine {
  val message = (items.firstOrNull { it.key == cut.fromKey } as? TranscriptItem.UserMessage)?.text?.trim()?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }
  val named = when {
    message == null -> "an earlier message"
    message.length <= CUT_QUOTE -> "before “$message”"
    else -> "before “${message.take(CUT_QUOTE).trimEnd()}…”"
  }
  val files = if (cut.filesRestored) "Files put back to how they were then." else "Files kept as they are."
  return CutLine("Went back to $named. $files", !running && cutIsLast(items, cut.key))
}

private const val CUT_QUOTE = 40

/**
 * Asks whether to go back, with [texts]. True: with the files; false: the conversation only; null: not at all.
 * A window of the platform's own: call it on the UI thread.
 */
fun askRewind(texts: RewindDialog): Boolean? {
  val keep = javax.swing.JRadioButton("Keep the files as they are now", true)
  val restore = javax.swing.JRadioButton("Put the files back too").apply { isEnabled = texts.restoreEnabled }
  javax.swing.ButtonGroup().apply { add(keep); add(restore) }
  fun note(text: String) = com.intellij.ui.components.JBLabel("<html><body style='width: 340px'>${com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(text)}</body></html>").apply {
    foreground = com.intellij.util.ui.UIUtil.getContextHelpForeground()
    border = com.intellij.util.ui.JBUI.Borders.compound(com.intellij.util.ui.JBUI.Borders.emptyLeft(KitSpace.s6), com.intellij.util.ui.JBUI.Borders.emptyBottom(KitSpace.s2))
    alignmentX = java.awt.Component.LEFT_ALIGNMENT
  }
  val dialog = object : com.intellij.openapi.ui.DialogWrapper(true) {
    init {
      title = texts.title
      setOKButtonText("Go Back")
      init()
    }

    override fun createCenterPanel(): javax.swing.JComponent = javax.swing.JPanel().apply {
      layout = javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS)
      add(com.intellij.ui.components.JBLabel("<html><body style='width: 364px'>${com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(texts.body)}</body></html>").apply {
        border = com.intellij.util.ui.JBUI.Borders.emptyBottom(KitSpace.s3)
        alignmentX = java.awt.Component.LEFT_ALIGNMENT
      })
      for ((button, text) in listOf(keep to texts.keepNote, restore to texts.restoreNote)) {
        button.alignmentX = java.awt.Component.LEFT_ALIGNMENT
        add(button)
        add(note(text))
      }
    }
  }
  return if (dialog.showAndGet()) restore.isSelected && texts.restoreEnabled else null
}

/** What the row of the user's own message offers: the mark of a steered one, and the two actions under it. */
data class UserRowOffer(val steer: Boolean, val copy: Boolean, val edit: Boolean)

/**
 * What the row of [message] offers. The actions are there only while the pointer is over the row ([hovered]) or the
 * keyboard is in it ([focused]); the mark of a steered message is not an action and always stands.
 */
fun userRowOffer(message: TranscriptItem.UserMessage, running: Boolean, hovered: Boolean, focused: Boolean): UserRowOffer {
  val shown = hovered || focused
  // A steered message is in the middle of a turn, and a running turn is not cut: see [rewindOffer].
  val steered = message.steer && !message.joined
  return UserRowOffer(steer = steered, copy = shown && message.text.isNotEmpty(), edit = shown && !steered && !running)
}

/** An action under an agent message: copy the text, send it to a thread, and the menu [MORE]. */
enum class RowAction { COPY, SEND, MORE }

/**
 * What the row of an agent message offers. Nothing stands there until the pointer is over the message ([hovered])
 * or the keyboard is in it ([focused]). [sendTo] says a list of threads can open: without it only [RowAction.COPY] stays.
 */
fun agentRowOffer(hovered: Boolean, focused: Boolean, sendTo: Boolean): List<RowAction> = when {
  !hovered && !focused -> emptyList()
  sendTo -> listOf(RowAction.COPY, RowAction.SEND, RowAction.MORE)
  else -> listOf(RowAction.COPY)
}

/** Where the keyboard stands in the row of the user's message, so that its actions can be reached without a pointer. */
enum class UserRowFocus { BUBBLE, ATTACHMENTS, NONE }

/** The part of the row of [message] that takes the keyboard: the bubble, or the attachments of a message without text. */
fun userRowFocus(message: TranscriptItem.UserMessage): UserRowFocus = when {
  message.text.isNotEmpty() -> UserRowFocus.BUBBLE
  message.attachments.isNotEmpty() -> UserRowFocus.ATTACHMENTS
  else -> UserRowFocus.NONE
}
