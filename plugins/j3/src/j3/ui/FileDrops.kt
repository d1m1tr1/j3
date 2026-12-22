package j3.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTransferAction
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.DragAndDropTransferable
import androidx.compose.ui.draganddrop.awtTransferable
import com.intellij.ide.dnd.FileCopyPasteUtil
import j3.ui.right.DRAG_FLAVOR
import j3.ui.right.FilesTransferable
import java.awt.Image
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTargetDropEvent
import java.nio.file.Path
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel

/** The words of a drag, from `messages/J3Drops.properties`. */
internal fun dropWord(key: String, vararg args: Any): String =
  java.util.ResourceBundle.getBundle("messages.J3Drops").getString(key).let { if (args.isEmpty()) it else java.text.MessageFormat.format(it, *args) }

/** What was dropped: files and folders, or the pixels of a picture that has no file, as a browser gives it. */
internal sealed interface Dropped {
  data class Files(val paths: List<Path>) : Dropped
  data class Picture(val image: Image) : Dropped
}

/** What a target takes. */
internal enum class DropKind { FILES, PICTURE }

/** The files of a drag, each once. A path that is not whole is left out. */
internal fun droppedPaths(data: Transferable): List<Path> = FileCopyPasteUtil.getFiles(data).orEmpty().filter { it.isAbsolute }.distinct()

/** Whether [data] can be something of [kinds]. It looks at the kinds of the data only, while the drag goes on. */
internal fun offers(data: Transferable, kinds: Set<DropKind>): Boolean =
  DropKind.FILES in kinds && FileCopyPasteUtil.isFileListFlavorAvailable(data.transferDataFlavors) ||
  DropKind.PICTURE in kinds && data.isDataFlavorSupported(DataFlavor.imageFlavor)

/** What [data] holds for a target that takes [kinds]. Files win over the pixels of one of them. Null for nothing. */
internal fun dropped(data: Transferable, kinds: Set<DropKind>): Dropped? {
  if (DropKind.FILES in kinds) droppedPaths(data).takeIf { it.isNotEmpty() }?.let { return Dropped.Files(it) }
  if (DropKind.PICTURE !in kinds || !data.isDataFlavorSupported(DataFlavor.imageFlavor)) return null
  return runCatching { data.getTransferData(DataFlavor.imageFlavor) as? Image }.getOrNull()?.let { Dropped.Picture(it) }
}

/** Whether j3 itself began the drag of [data]. */
internal fun ownDrag(data: Transferable): Boolean = data.isDataFlavorSupported(DRAG_FLAVOR)

/**
 * Takes what is dropped here. [over] says when a drop would land here, and when it would not any more: after Escape,
 * a drop, and a move to another place or to a target inside this one. The files stay where they are: a drop copies.
 */
@Composable
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
internal fun Modifier.dropTarget(kinds: Set<DropKind>, enabled: Boolean, over: (Boolean) -> Unit, takes: (Transferable) -> Boolean = { true }, drop: (Dropped) -> Unit): Modifier {
  val latestOver by rememberUpdatedState(over)
  val latestDrop by rememberUpdatedState(drop)
  val latestTakes by rememberUpdatedState(takes)
  val latestEnabled by rememberUpdatedState(enabled)
  DisposableEffect(Unit) { onDispose { latestOver(false) } }
  val target = remember(kinds) {
    object : DragAndDropTarget {
      override fun onEntered(event: DragAndDropEvent) = latestOver(latestEnabled)
      override fun onMoved(event: DragAndDropEvent) = latestOver(latestEnabled)
      override fun onExited(event: DragAndDropEvent) = latestOver(false)
      override fun onEnded(event: DragAndDropEvent) = latestOver(false)

      override fun onDrop(event: DragAndDropEvent): Boolean {
        latestOver(false)
        if (!latestEnabled) return false
        (event.nativeEvent as? DropTargetDropEvent)?.let {
          // The source is told that its files were copied, never that they were moved.
          if (it.sourceActions and DnDConstants.ACTION_COPY == 0) return false
          if (it.dropAction != DnDConstants.ACTION_COPY) it.acceptDrop(DnDConstants.ACTION_COPY)
        }
        latestDrop(runCatching { dropped(event.awtTransferable, kinds) }.getOrNull() ?: return false)
        return true
      }
    }
  }
  return dragAndDropTarget(
    shouldStartDragAndDrop = { event -> runCatching { event.awtTransferable.let { offers(it, kinds) && latestTakes(it) } }.getOrDefault(false) }, target = target,
  )
}

/** Lets the user drag the file at [path] out of this part, as a copy. */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
internal fun Modifier.dragFile(path: String): Modifier = dragAndDropSource {
  val file = runCatching { Path.of(path) }.getOrNull()?.takeIf { it.isAbsolute } ?: return@dragAndDropSource null
  DragAndDropTransferData(DragAndDropTransferable(FilesTransferable(listOf(file), null, dragged = true)), listOf(DragAndDropTransferAction.Copy))
}

/** What was dropped on a conversation or its message box, on its way into that very box. Used on the UI thread. */
internal class BoxDrops {
  /** Whether a drop would land in the box now. */
  var over by mutableStateOf(false)

  private val waiting = Channel<Dropped>(Channel.UNLIMITED)
  val arrived: ReceiveChannel<Dropped> get() = waiting

  fun drop(what: Dropped) {
    waiting.trySend(what)
  }
}

/** The drops of the conversation that the message box belongs to; null for a box that stands alone. */
internal val LocalBoxDrops = staticCompositionLocalOf<BoxDrops?> { null }

/** The conversation and its box: files, folders and pictures that are dropped here go into the box. */
@Composable
internal fun Modifier.boxDropTarget(drops: BoxDrops, enabled: Boolean): Modifier =
  dropTarget(setOf(DropKind.FILES, DropKind.PICTURE), enabled, over = { drops.over = it }, drop = drops::drop)

/** Draws a target as while something is dragged over it, for a picture: the id of a thread with `box:` or `row:` before it, or `projects`. */
internal object DropDev {
  val shown = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
}
