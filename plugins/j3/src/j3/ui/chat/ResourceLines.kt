package j3.ui.chat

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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import j3.actions.AskedRow
import j3.actions.ResourceHolders
import j3.actions.ThreadResources
import j3.actions.WaitRow
import j3.actions.askedWords
import j3.actions.waitingNote
import j3.actions.waitingWords
import j3.ui.J3Palette
import j3.ui.Shade
import j3.ui.shadeColor
import org.jetbrains.jewel.ui.component.Text

/** What the user does with the lines about resources. */
class ResourceActions(
  val askRelease: (WaitRow) -> Unit = {}, val cancel: (WaitRow) -> Unit = {}, val stop: (AskedRow) -> Unit = {}, val notNow: (AskedRow) -> Unit = {},
)

private val WAIT_LINE = Shade(0xE0C46C, 0x6B5A2E)

@Composable
private fun LineButton(text: String, onClick: () -> Unit) {
  val shape = RoundedCornerShape(6.dp)
  Text(text, color = shadeColor(J3Palette.text), maxLines = 1, softWrap = false,
       modifier = Modifier.clip(shape).border(1.dp, shadeColor(J3Palette.strongLine), shape).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp, vertical = 2.dp))
}

/**
 * The lines of a thread about the things only one thread may hold, as the board `Resources` draws them. A command
 * of this thread that waits: an amber card with `Ask it to release` and `Cancel`. A resource this thread holds and
 * another thread asked for: a card with `Stop <command>` and `Not now`. [titleOf] names a thread. j3 stops nothing
 * by itself: every button here is the user's press.
 */
@Composable
fun ResourceCards(view: ThreadResources, titleOf: (String) -> String, actions: ResourceActions) {
  if (view.waits.isEmpty() && view.asked.isEmpty()) return
  val shape = RoundedCornerShape(8.dp)
  val dim = shadeColor(J3Palette.dim)
  val quiet = shadeColor(J3Palette.quiet)
  @Composable
  fun words(before: String, name: String, after: String, modifier: Modifier) = Text(buildAnnotatedString {
    append(before)
    withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp)) { append(name) }
    withStyle(SpanStyle(color = dim)) { append(after) }
  }, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)
  DisableSelection {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      for (wait in view.waits) {
        Column(Modifier.fillMaxWidth().border(1.dp, shadeColor(WAIT_LINE), shape).padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            val holder = plain(j3.actions.holderShown(wait, titleOf), 40, oneLine = true)
            val (before, after) = if (wait.stopping) j3.actions.stoppingWords(holder) else waitingWords(holder, wait.sinceMs)
            words(before, wait.name, after, Modifier.weight(1f))
            LineButton("Ask it to release") { actions.askRelease(wait) }
            LineButton("Cancel") { actions.cancel(wait) }
          }
          Text(waitingNote(plain(wait.command, 40, oneLine = true)), color = quiet, fontSize = 12.sp)
        }
      }
      for (asked in view.asked) {
        Row(Modifier.fillMaxWidth().border(1.dp, shadeColor(J3Palette.line), shape).padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
          val command = plain(asked.command, 40, oneLine = true)
          val (before, after) = askedWords(plain(titleOf(asked.waiter), 40, oneLine = true), command, asked.sinceMs)
          words(before, asked.name, after, Modifier.weight(1f))
          LineButton("Stop $command") { actions.stop(asked) }
          LineButton("Not now") { actions.notNow(asked) }
        }
      }
    }
  }
}

/** [ResourceCards] of the thread [threadId], from what this run of j3 holds. Looked at again with every change, and now and then for the times. */
@Composable
fun ResourceLines(threadId: String, titleOf: (String) -> String) {
  val holders = ResourceHolders.shared
  val revision by holders.revision.collectAsState()
  val tick by produceState(0, revision) {
    while (true) {
      kotlinx.coroutines.delay(5_000)
      value++
    }
  }
  val view = androidx.compose.runtime.remember(revision, tick, threadId) { holders.view(threadId) }
  ResourceCards(view, titleOf, ResourceActions(
    // Each line is of one project: the same name of a command in another project is another command.
    askRelease = { wait -> holders.askRelease(wait.project, threadId, wait.command) },
    cancel = { wait -> holders.cancel(wait.project, threadId, wait.command) },
    stop = { asked -> holders.stop(asked.project, threadId, asked.command) },
    notNow = { asked -> holders.notNow(asked.project, threadId, asked.name) },
  ))
}
