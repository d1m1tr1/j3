package j3.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import j3.agents.Attachment
import j3.ui.dragFile
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.ui.component.Text

/*
 * The attachments of a sent message as they are drawn (spec 2026-12-10, board `Pictures`): each picture as the
 * picture itself, then each other file as its name. The rules are in `MessagePictures.kt`.
 */

/** Opens the file of a picture that went with a message in the picture tab; null where no tab can open. */
internal val LocalOpenPicture = androidx.compose.runtime.compositionLocalOf<((path: String) -> Unit)?> { null }

/** A decoded picture as it is drawn, the size it is shown at, and what its file was when it was read. */
internal class ShownPicture(val bitmap: ImageBitmap, val shown: PictureBox, val stamp: PictureStamp)

/** The decoded pictures of sent messages that are kept: see [PictureStore]. */
internal val MessagePictureStore: PictureStore<ShownPicture> = PictureStore()

/** Where the pictures of sent messages are read and decoded: two at a time, so that a thread with many large pictures does not fill the memory at once. */
private val MESSAGE_PICTURE_READS = Dispatchers.IO.limitedParallelism(2)

/**
 * The picture of the file [path] as the disk has it now, for the row that has [key]: the kept one while the file is
 * the file it was read from, else a new read. A file that is gone or changed loses its kept picture. A file in j3's
 * folder [home] behind a link is not read. Off the UI thread.
 */
internal fun currentMessagePicture(key: String, path: String, count: Int, scale: Float, home: java.nio.file.Path? = j3Home()): ShownPicture? {
  val inside = inJ3Folder(path, home)
  // A link on the way, in j3's folder, leads out of it: not even its stamp is asked.
  if (inside && !plainBelow(path, home)) {
    MessagePictureStore.remove(key)
    return null
  }
  val now = messagePictureStamp(path)
  val kept = MessagePictureStore.get(key)
  if (kept != null && keptPictureGood(kept.stamp, now)) return kept
  MessagePictureStore.remove(key)
  if (now == null) return null
  // A copy is read strictly below j3's folder. An attachment of an old thread lies where the user picked it, and is
  // trusted there: below its own folder, through no link.
  val roots = if (inside) listOfNotNull(home) else j3.ui.files.trustedRoots() + j3.ui.files.attachedFolder(path)
  // The stamp that is kept is of the bytes that were read: a file that changed during the read is read again.
  val (read, stamp) = steadyRead({ messagePictureStamp(path) }) { loadMessagePicture(path, count, scale, roots) } ?: return null
  return ShownPicture(read.image.toComposeImageBitmap(), read.shown, stamp).also { MessagePictureStore.put(key, it) }
}

/** Opens the pictures of sent messages in the picture tab of its project. Its work ends with the project. Used on the UI thread. */
@Service(Service.Level.PROJECT)
internal class MessagePictureOpener(private val project: Project, private val scope: CoroutineScope) {
  private var pending: Job? = null

  /**
   * Opens the file [path] in the picture tab. The file is found off the UI thread. A file that is gone, or that the
   * picture tab does not open, opens nothing. The tab reads the file by its own rules, through no link. A press
   * that comes before the last one was done takes its place.
   */
  fun open(path: String) {
    pending?.cancel()
    pending = scope.launch(Dispatchers.IO) {
      val file = try { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(java.nio.file.Path.of(path)) } catch (_: java.nio.file.InvalidPathException) { null } ?: return@launch
      if (file.isDirectory || !j3.ui.files.isPictureName(file.name)) return@launch
      // The user attached it: the tab trusts it where it lies.
      j3.ui.files.trustAttachment(path)
      withContext(Dispatchers.EDT) { if (!project.isDisposed) FileEditorManager.getInstance(project).openFile(file, true) }
    }
  }
}

/** Opens the file [path] in the picture tab of [project]: see [MessagePictureOpener]. */
internal fun openMessagePicture(project: Project, path: String) {
  if (!project.isDisposed) project.service<MessagePictureOpener>().open(path)
}

/**
 * The row of the attachments of a sent message, at the right: the pictures, 8 between them, then the names of the
 * other files. The row goes to a new line when it is full. [modifier] is of the whole row.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SentAttachments(attachments: List<Attachment>, modifier: Modifier = Modifier) {
  val parts = remember(attachments) { messageAttachments(attachments) }
  FlowRow(
    modifier, horizontalArrangement = Arrangement.spacedBy(S.s2, Alignment.End), verticalArrangement = Arrangement.spacedBy(S.s2),
    itemVerticalAlignment = Alignment.Bottom,
  ) {
    for (picture in parts.pictures) Box(Modifier.dragAttachment(picture.path)) { SentPicture(picture, parts.pictures.size) }
    for (other in parts.others) Box(Modifier.dragAttachment(other.path)) { AttachmentName(other.name) }
  }
}

/** The name of an attachment, dim: a file that is no picture, and a picture until it is read or when it cannot be read. */
@Composable
private fun AttachmentName(name: String) {
  val colors = Kit.colors
  Text(name, color = colors.inkMuted, maxLines = 1,
       modifier = Modifier.border(KitSpace.stroke, colors.border, RoundedCornerShape(KitRadius.dp.card)).padding(horizontal = S.s2, vertical = S.s0_5))
}

/**
 * A picture that went with a message, as one of [count]. It is read and decoded off the UI thread, once: a picture
 * that is kept is drawn at once. A press, Enter or Space opens it in the picture tab.
 */
@Composable
private fun SentPicture(attachment: Attachment, count: Int) {
  val scale = LocalDensity.current.density
  val key = messagePictureKey(attachment.path, count, scale)
  // A row that is used again for another file starts with nothing of the file before.
  val shown = androidx.compose.runtime.key(key) {
    // A kept picture is drawn at once. The disk is then asked, off the UI thread, whether the file is still that file.
    val picture by produceState(MessagePictureStore.get(key), key) {
      value = withContext(MESSAGE_PICTURE_READS) { currentMessagePicture(key, attachment.path, count, scale) }
    }
    picture
  }
  if (shown == null) {
    AttachmentName(attachment.name)
    return
  }
  SentPictureImage(attachment, shown)
}

/** The picture [shown] of a sent message: a press, Enter or Space opens it in the picture tab. */
@Composable
private fun SentPictureImage(attachment: Attachment, shown: ShownPicture) {
  val open = LocalOpenPicture.current
  var focused by remember { mutableStateOf(false) }
  val shape = RoundedCornerShape(KitRadius.dp.card)
  val line = if (focused) Kit.colors.focusRing else Kit.colors.border
  val press = { open?.invoke(attachment.path); Unit }
  KitTooltip(attachment.name) {
    Image(
      shown.bitmap, contentDescription = messagePictureName(attachment.name), contentScale = ContentScale.FillBounds,
      modifier = Modifier.size(shown.shown.width.dp, shown.shown.height.dp).clip(shape).border(KitSpace.stroke, line, shape)
        .onFocusChanged { focused = it.isFocused }
        .onKeyEvent { event ->
          val opens = event.key == Key.Enter || event.key == Key.NumPadEnter || event.key == Key.Spacebar
          if (opens && event.type == KeyEventType.KeyUp) press()
          opens
        }
        .focusable()
        .pointerHoverIcon(PointerIcon.Hand)
        .pointerInput(attachment.path, open) { detectTapGestures(onTap = { press() }) }
        .semantics { role = Role.Button; onClick { press(); true } },
    )
  }
}

/** Lets the file of an attachment be dragged out, as long as it may be read ([readableAttachment]) and is there. */
@Composable
internal fun Modifier.dragAttachment(path: String): Modifier {
  val there by androidx.compose.runtime.key(path) {
    produceState(false, path) {
      value = withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { readableAttachment(path) && java.nio.file.Files.isRegularFile(java.nio.file.Path.of(path)) }.getOrDefault(false) }
    }
  }
  return if (there) dragFile(path) else this
}
