package j3.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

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
 * the file it was read from, else a new read. A file that is gone or changed loses its kept picture. A file outside
 * j3's folder [home] is never read here ([readsByItself]). Off the UI thread.
 */
internal fun currentMessagePicture(key: String, path: String, count: Int, scale: Float, home: java.nio.file.Path? = j3Home()): ShownPicture? {
  // A file outside j3's folder is not asked about: what Read once read in this run is shown, else nothing.
  if (!readsByItself(path, home)) return MessagePictureStore.get(key)
  // A link on the way, in j3's folder, leads out of it: not even its stamp is asked.
  if (!plainBelow(path, home)) {
    MessagePictureStore.remove(key)
    return null
  }
  val now = messagePictureStamp(path)
  val kept = MessagePictureStore.get(key)
  if (kept != null && keptPictureGood(kept.stamp, now)) return kept
  MessagePictureStore.remove(key)
  if (now == null) return null
  // The stamp that is kept is of the bytes that were read: a file that changed during the read is read again.
  // Read strictly below j3's folder: no link is followed out of it.
  val (read, stamp) = steadyRead({ messagePictureStamp(path) }) { loadMessagePicture(path, count, scale, listOfNotNull(home)) } ?: return null
  return ShownPicture(read.image.toComposeImageBitmap(), read.shown, stamp).also { MessagePictureStore.put(key, it) }
}

/**
 * The picture of the file [path] outside j3's folder, read once because the user pressed Read once: as the picture
 * tab reads it, below [roots] or through no link at all. It is kept for the row that has [key] for this run of j3.
 * Null for a file that is gone, too large, behind a link or no picture. Off the UI thread.
 */
internal fun readMessagePictureOnce(key: String, path: String, count: Int, scale: Float, roots: List<java.nio.file.Path> = j3.ui.files.trustedRoots()): ShownPicture? {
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
    modifier, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(8.dp),
    itemVerticalAlignment = Alignment.Bottom,
  ) {
    for (picture in parts.pictures) SentPicture(picture, parts.pictures.size)
    for (other in parts.others) AttachmentName(other.name)
  }
}

/** The name of an attachment, dim: a file that is no picture, and a picture until it is read or when it cannot be read. */
@Composable
private fun AttachmentName(name: String) {
  val colors = JewelTheme.globalColors
  Text(name, color = colors.text.info, maxLines = 1,
       modifier = Modifier.border(1.dp, colors.borders.normal, RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 2.dp))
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
  // A file outside j3's folder is not read by itself: its name, and Read once.
  val outside = remember(attachment.path) { !readsByItself(attachment.path) }
  var once by remember(key) { mutableStateOf<ShownPicture?>(null) }
  var failed by remember(key) { mutableStateOf(false) }
  val reads = androidx.compose.runtime.rememberCoroutineScope()
  val picture = once ?: shown
  if (picture == null) {
    if (!outside) AttachmentName(attachment.name)
    else OutsidePicture(attachment, failed) {
      reads.launch {
        val read = withContext(MESSAGE_PICTURE_READS) { readMessagePictureOnce(key, attachment.path, count, scale) }
        if (read == null) failed = true else once = read
      }
    }
    return
  }
  SentPictureImage(attachment, picture)
}

/**
 * A picture under a sent message whose file lies outside j3's folder, before it is read: its name, dim, and Read
 * once, which reads it one time. After a read that [failed]: its name and that it cannot be read.
 */
@Composable
private fun OutsidePicture(attachment: Attachment, failed: Boolean, onRead: () -> Unit) {
  val colors = JewelTheme.globalColors
  val link = j3.ui.shadeColor(j3.ui.J3Palette.link)
  androidx.compose.foundation.layout.Row(
    Modifier.border(1.dp, colors.borders.normal, RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    androidx.compose.foundation.Canvas(Modifier.size(14.dp)) { pictureGlyph(colors.text.info) }
    Text(attachment.name, color = colors.text.info, maxLines = 1)
    Text("·", color = colors.text.info)
    if (failed) Text("cannot be read", color = colors.text.info, maxLines = 1)
    else Tooltip(tooltip = { Text(outsideTip(attachment.path, System.getProperty("user.home").orEmpty())) }) {
      Text("Read once", color = link, maxLines = 1, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
           modifier = Modifier.pointerHoverIcon(PointerIcon.Hand).clickable(role = Role.Button, onClick = onRead))
    }
  }
}

/** The picture [shown] of a sent message: a press, Enter or Space opens it in the picture tab. */
@Composable
private fun SentPictureImage(attachment: Attachment, shown: ShownPicture) {
  val open = LocalOpenPicture.current
  var focused by remember { mutableStateOf(false) }
  val shape = RoundedCornerShape(10.dp)
  val line = if (focused) JewelTheme.globalColors.outlines.focused else j3.ui.themeColor(j3.ui.ThemeKeys.LINE, j3.ui.J3Palette.line)
  val press = { open?.invoke(attachment.path); Unit }
  Tooltip(tooltip = { Text(attachment.name) }) {
    Image(
      shown.bitmap, contentDescription = messagePictureName(attachment.name), contentScale = ContentScale.FillBounds,
      modifier = Modifier.size(shown.shown.width.dp, shown.shown.height.dp).clip(shape).border(1.dp, line, shape)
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
