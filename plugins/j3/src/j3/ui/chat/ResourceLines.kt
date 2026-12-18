package j3.ui.chat

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import j3.actions.AskedRow
import j3.actions.ResourceHolders
import j3.actions.ThreadResources
import j3.actions.WaitRow
import j3.actions.askedWords
import j3.actions.waitingNote
import j3.actions.waitingWords
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import org.jetbrains.jewel.ui.component.Text

/** What the user does with the lines about resources. */
class ResourceActions(
  val askRelease: (WaitRow) -> Unit = {}, val cancel: (WaitRow) -> Unit = {}, val stop: (AskedRow) -> Unit = {}, val notNow: (AskedRow) -> Unit = {},
)

@Composable
private fun LineButton(text: String, onClick: () -> Unit) {
  KitButton(text, onClick)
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
  val shape = RoundedCornerShape(KitRadius.dp.card)
  val dim = Kit.colors.inkMuted
  val quiet = Kit.colors.inkMuted
  @Composable
  fun words(before: String, name: String, after: String) = Text(buildAnnotatedString {
    append(before)
    withStyle(Kit.type.code.toSpanStyle()) { append(name) }
    withStyle(SpanStyle(color = dim)) { append(after) }
  }, style = Kit.type.body)
  DisableSelection {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(S.s2)) {
      for (wait in view.waits) {
        Column(Modifier.fillMaxWidth().border(KitSpace.stroke, Kit.colors.warning, shape).padding(horizontal = S.s4, vertical = S.s3), verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
          ChatCardActions {
            val holder = plain(j3.actions.holderShown(wait, titleOf), 40, oneLine = true)
            val (before, after) = if (wait.stopping) j3.actions.stoppingWords(holder) else waitingWords(holder, wait.sinceMs)
            words(before, wait.name, after)
            LineButton("Ask it to release") { actions.askRelease(wait) }
            LineButton("Cancel") { actions.cancel(wait) }
          }
          Text(waitingNote(plain(wait.command, 40, oneLine = true)), color = quiet, style = Kit.type.secondary)
        }
      }
      for (asked in view.asked) {
        ChatCardActions(Modifier.fillMaxWidth().border(KitSpace.stroke, Kit.colors.border, shape).padding(horizontal = S.s4, vertical = S.s3)) {
          val command = plain(asked.command, 40, oneLine = true)
          val (before, after) = askedWords(plain(titleOf(asked.waiter), 40, oneLine = true), command, asked.sinceMs)
          words(before, asked.name, after)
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
