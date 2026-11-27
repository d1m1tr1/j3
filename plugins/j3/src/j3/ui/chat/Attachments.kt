package j3.ui.chat

import j3.agents.Attachment
import j3.agents.AttachmentKind
import j3.agents.MAX_IMAGES
import j3.agents.MAX_IMAGE_BYTES
import j3.agents.PromptCapabilities
import j3.agents.attachmentProblem
import j3.agents.sizeText
import java.nio.file.Files
import java.nio.file.Path

sealed interface AttachCheck {
  data class Ok(val attachment: Attachment) : AttachCheck
  data class Refused(val reason: String) : AttachCheck
}

/** The image formats agents take as images, by file ending. Anything else goes as a link to the file. */
private val IMAGE_TYPES = mapOf("png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif", "webp" to "image/webp")

/**
 * Whether [file] can be attached given what is already attached and what the agent takes. Reasons are whole sentences
 * for the user. Reads the file's attributes: not for the UI thread.
 */
fun checkAttachment(file: Path, already: List<Attachment>, capabilities: PromptCapabilities): AttachCheck {
  val path = file.toAbsolutePath().normalize()
  val name = path.fileName?.toString() ?: path.toString()
  val mime = IMAGE_TYPES[name.substringAfterLast('.', "").lowercase()]
  val reason = when {
    Files.isDirectory(path) -> "$name is a folder. Attach the files in it one by one."
    !Files.isRegularFile(path) -> "$name was not found."
    !Files.isReadable(path) -> "$name cannot be read."
    already.any { it.path == path.toString() } -> "$name is already attached."
    mime != null && !capabilities.images -> "This agent does not take images, so $name was not attached."
    mime == null && !capabilities.files -> "This agent does not take files, so $name was not attached."
    mime != null && already.count { it.kind == AttachmentKind.IMAGE } >= MAX_IMAGES -> "A message can carry at most $MAX_IMAGES images."
    mime != null && Files.size(path) > MAX_IMAGE_BYTES -> "$name is ${sizeText(Files.size(path))}. An image can be at most 5 MB."
    else -> null
  }
  if (reason != null) return AttachCheck.Refused(reason)
  return AttachCheck.Ok(Attachment(path.toString(), name, if (mime != null) AttachmentKind.IMAGE else AttachmentKind.FILE, mime))
}

/** A chip's text: `screenshot.png`, or with a size `error.log · 14 KB`. */
fun attachmentChip(a: Attachment, sizeBytes: Long?): String = if (sizeBytes == null) a.name else "${a.name} · ${sizeText(sizeBytes)}"

/** Checked again at the moment of sending; the first problem found, or null. Not for the UI thread. */
fun firstProblem(attachments: List<Attachment>): String? {
  val images = attachments.count { it.kind == AttachmentKind.IMAGE }
  if (images > MAX_IMAGES) return "A message can carry at most $MAX_IMAGES images; this one has $images."
  return attachments.firstNotNullOfOrNull(::attachmentProblem)
}

/** A paste of this much text is offered as a file instead. */
fun offeredAsFile(pasted: String): Boolean = pasted.length > LONG_PASTE

private const val LONG_PASTE = 5_000
