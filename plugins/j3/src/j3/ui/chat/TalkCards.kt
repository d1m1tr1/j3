package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import j3.threads.TranscriptItem
import j3.ui.J3Palette
import j3.ui.shadeColor
import org.jetbrains.jewel.ui.component.Text

/*
 * What threads that message each other draw in a conversation, as the board `Talk` (2026-12-01) has it. A message of
 * another thread's agent is its own card, never drawn as the user's: the other thread's title, its agent, and `not
 * from you`, over the text as a quote. The text is drawn as plain text: nothing in it is read as Markdown.
 */

/** The width of a card of the board. */
private val CARD_MAX = 520.dp

/** The title of another thread as a link that opens it; plain words when there is no way to open it. */
@Composable
private fun ThreadLink(title: String, threadId: String, open: ((String) -> Unit)?) {
  if (open == null) Text(title, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
  else Text(title, color = shadeColor(J3Palette.link), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable(role = Role.Button) { open(threadId) })
}

/** The frame of a card: 10 by 12 around, a line of 1 px with corners of 8, on the ground of the board's cards. */
@Composable
private fun TalkFrame(content: @Composable () -> Unit) {
  val shape = RoundedCornerShape(8.dp)
  Column(
    Modifier.widthIn(max = CARD_MAX).fillMaxWidth().background(shadeColor(J3Palette.hover), shape).border(1.dp, shadeColor(J3Palette.line), shape)
      .padding(horizontal = 12.dp, vertical = 10.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) { content() }
}

/** Board `Talk` 1: `⇄ From <title> · <agent>`, `not from you` at the right, and the text under a line of 2 at its left. */
@Composable
internal fun FromThreadCard(item: TranscriptItem.FromThread, open: ((String) -> Unit)?) {
  TalkFrame {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
      Text("⇄", color = shadeColor(J3Palette.talkMark))
      Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
        Text("From ", maxLines = 1, softWrap = false)
        ThreadLink(item.fromTitle, item.fromThread, open)
        Text(" · ${item.fromAgent}", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      }
      Text(j3.talk.NOT_FROM_YOU, color = shadeColor(J3Palette.dim), fontSize = 12.sp, maxLines = 1, softWrap = false)
    }
    Row(Modifier.height(IntrinsicSize.Min)) {
      Box(Modifier.width(2.dp).fillMaxHeight().background(shadeColor(J3Palette.strongLine)))
      SelectionContainer { Text(item.text, modifier = Modifier.padding(start = 10.dp)) }
    }
  }
}

/**
 * Board `Talk` 2: the sender's card under `Ask each time`. `Send a message to another thread` and the sender's agent,
 * `To <title> · <agent> · <project>`, the text on the panel's ground, `Send once` and `Deny`. Once answered it is one
 * quiet line ([j3.talk.askOutcome]).
 */
@Composable
internal fun TalkAskCard(item: TranscriptItem.TalkAsk, open: ((String) -> Unit)?, answer: (Boolean) -> Unit) {
  val dim = shadeColor(J3Palette.dim)
  j3.talk.askOutcome(item.state, item.toTitle)?.let { said ->
    Text(said, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    return
  }
  TalkFrame {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(j3.talk.ASK_CARD_TITLE, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(item.agent, color = dim, fontSize = 12.sp, maxLines = 1, softWrap = false)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
      Text("To", color = dim)
      Row(verticalAlignment = Alignment.CenterVertically) {
        ThreadLink(item.toTitle, item.toThread, open)
        Text(" · ${item.toAgent} · ${item.toProject}", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      }
    }
    SelectionContainer {
      Text(item.text, modifier = Modifier.fillMaxWidth().background(shadeColor(J3Palette.panel), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 6.dp))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      PillButton(j3.talk.SEND_ONCE, primary = true, tip = "Sends this one message. The next one asks again") { answer(true) }
      PillButton(j3.talk.DENY, primary = false, tip = "Nothing is sent; the agent is told no") { answer(false) }
    }
  }
}

/**
 * Board `Talk` 3: six in a row without the user. A line of 3 in amber at the left, on the cards' ground, the
 * sentence, and `Continue` until it was pressed in either thread.
 */
@Composable
internal fun TalkPausedNotice(item: TranscriptItem.TalkPaused, onContinue: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().background(shadeColor(J3Palette.hover), RoundedCornerShape(4.dp)).height(IntrinsicSize.Min).semantics { liveRegion = LiveRegionMode.Polite },
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.width(3.dp).fillMaxHeight().background(shadeColor(J3Palette.ranRunning)))
    Row(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(j3.talk.pausedNotice(item.otherTitle), modifier = Modifier.weight(1f))
      if (!item.continued) PillButton(j3.talk.CONTINUE, primary = false, tip = "Your word: the two threads may go on messaging") { onContinue() }
    }
  }
}
