package j3.ui.chat

import j3.agents.Attachment
import j3.agents.AttachmentKind
import j3.agents.MAX_IMAGES
import j3.agents.MAX_IMAGE_BYTES
import j3.agents.PromptCapabilities
import j3.agents.attachmentsProblem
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
    // A file that j3 copied is named by its copy and by the place it came from.
    already.any { it.path == path.toString() || it.source == path.toString() } -> "$name is already attached."
    mime != null && !capabilities.images -> "This agent does not take images, so $name was not attached."
    mime == null && !capabilities.files -> "This agent does not take files, so $name was not attached."
    mime != null && already.count { it.kind == AttachmentKind.IMAGE } >= MAX_IMAGES -> "A message can carry at most $MAX_IMAGES images."
    mime != null && Files.size(path) > MAX_IMAGE_BYTES -> "$name is ${sizeText(Files.size(path))}. An image can be at most 5 MB."
    else -> null
  }
  if (reason != null) return AttachCheck.Refused(reason)
  return AttachCheck.Ok(Attachment(path.toString(), name, if (mime != null) AttachmentKind.IMAGE else AttachmentKind.FILE, mime))
}

/**
 * What a chip says about its file, as read from the disk. A part that is not known is null: the bytes of a file that
 * is gone, the points of a file that is no picture, the lines of a file that is no pasted text.
 */
data class AttachmentFacts(val bytes: Long?, val width: Int?, val height: Int?, val lines: Int?, val firstLine: String?)

/** The two lines of a chip. [detail] is empty when there is nothing to say. */
data class ChipText(val title: String, val detail: String)

/**
 * The chip of an attachment. A picture: `Pasted image` or the file's name, and `PNG · 1280×720 · 214 KB`. A text
 * that was pasted ([pasted], see [isPasted]): `Pasted text · 42 lines`, and its first line that says something. Any
 * other file: its name, and its size. What [facts] do not know is left out. A file that was not [copied] into the
 * thread says so.
 */
fun attachmentChip(a: Attachment, facts: AttachmentFacts?, pasted: Boolean, copied: Boolean = true): ChipText =
  chipOf(a, facts, pasted).let { if (copied) it else it.copy(detail = listOf(it.detail, "not copied").filter { part -> part.isNotEmpty() }.joinToString(" · ")) }

private fun chipOf(a: Attachment, facts: AttachmentFacts?, pasted: Boolean): ChipText = when {
  a.kind == AttachmentKind.IMAGE -> ChipText(
    if (pasted) "Pasted image" else a.name,
    listOfNotNull(
      (a.mimeType?.substringAfter('/', "")?.takeIf { it.isNotEmpty() } ?: a.name.substringAfterLast('.', "")).uppercase().takeIf { it.isNotEmpty() },
      facts?.width?.let { width -> facts.height?.let { "$width×$it" } },
      facts?.bytes?.let { sizeText(it) },
    ).joinToString(" · "),
  )
  pasted -> ChipText("Pasted text" + (facts?.lines?.let { " · $it ${if (it == 1) "line" else "lines"}" } ?: ""), facts?.firstLine.orEmpty())
  else -> ChipText(a.name, facts?.bytes?.let { sizeText(it) }.orEmpty())
}

/** The most bytes of a file that is no image that j3 copies into the thread. A larger file goes as a link to where it is, as before. */
const val MAX_COPY_BYTES = 50L * 1024 * 1024

/**
 * Copies the file [source] into [folder], under the same name, and returns the copy. A link is copied as what it leads
 * to: the user picked it. Null when the file has more than [cap] bytes by the time it is read: the half-made copy is
 * removed. Throws when it cannot be read or written, also then with no copy left. Not for the UI thread.
 */
fun copyAttached(source: Path, folder: Path, cap: Long): Path? {
  val copy = folder.resolve(source.fileName.toString())
  var whole = false
  // Only a file this call made is removed: a file that was there before is left as it was.
  var made = false
  try {
    Files.newInputStream(source).use { input ->
      // A copy is never written over: the folder is new for each copy.
      Files.newOutputStream(copy, java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE).also { made = true }.use { output ->
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
          val read = input.read(buffer)
          if (read < 0) break
          total += read
          // A file that grew since it was looked at is not copied past the cap.
          if (total > cap) return null
          output.write(buffer, 0, read)
        }
      }
    }
    whole = true
    return copy
  }
  finally {
    if (!whole && made) try { Files.deleteIfExists(copy) } catch (_: java.io.IOException) {}
  }
}

/** j3's own folder, as the attachments know it; null when it cannot be named (a test with no home of its own). */
fun j3Home(): Path? = try { j3.J3Paths.home().toAbsolutePath().normalize() } catch (_: Exception) { null }

/**
 * Whether j3 reads the file at [path] by itself, to show it: only when the path, made normal, lies below j3's own
 * folder [home]. A file of an old thread that lies anywhere else, on the Desktop say, is read only when the user
 * presses Read once: else macOS can ask the user to let j3 in with nothing done. Asks nothing of the disk.
 */
fun readsByItself(path: String, home: Path? = j3Home()): Boolean {
  if (home == null || path.isEmpty()) return false
  val file = try { Path.of(path) } catch (_: Exception) { return false }
  if (!file.isAbsolute) return false
  val normal = file.normalize()
  val root = home.toAbsolutePath().normalize()
  return normal != root && normal.startsWith(root)
}

/**
 * [readsByItself], and the disk agrees: each part of the path below [home] is looked at itself, from the top down,
 * and none is a link. Each look stays inside j3's folder: a link is found before anything behind it is asked. A
 * path with two dots in it, a file that is gone and a look that fails are no. Not for the UI thread.
 */
fun plainBelow(path: String, home: Path? = j3Home()): Boolean {
  if (home == null || !readsByItself(path, home)) return false
  val file = try { Path.of(path) } catch (_: Exception) { return false }
  // Two dots after a link lead where the link leads: only a path that is normal as written is taken.
  if (file != file.normalize()) return false
  val root = home.toAbsolutePath().normalize()
  var at = root
  for (part in root.relativize(file)) {
    at = at.resolve(part)
    val facts = try {
      Files.readAttributes(at, java.nio.file.attribute.BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
    }
    catch (_: Exception) {
      return false
    }
    if (facts.isSymbolicLink) return false
  }
  return true
}

/** The second line of a chip whose file lies outside j3's folder: what was found, once it was [read]; else that it is not read. */
fun outsideDetail(chip: ChipText, read: Boolean, facts: AttachmentFacts?): String = when {
  facts != null -> chip.detail
  read -> "Cannot be read"
  else -> "Outside j3 · not read"
}

/** The tooltip of a picture outside j3's folder: the folder it lies in, the home of the user [userHome] as `~`. */
fun outsideTip(path: String, userHome: String): String {
  val tail = "outside j3. j3 reads it only when you press, and keeps no copy."
  val folder = try { Path.of(path).parent?.toString() } catch (_: Exception) { null } ?: return tail.replaceFirstChar { it.uppercase() }
  val shown = when {
    userHome.isNotEmpty() && folder == userHome -> "~"
    userHome.isNotEmpty() && folder.startsWith("$userHome/") -> "~" + folder.removePrefix(userHome)
    else -> folder
  }
  return "In $shown, $tail"
}

private val PASTED_NAME = Regex("pasted-\\d+-\\d+\\.(png|txt)")

/**
 * Whether [a] is a file j3 made from a paste: it lies directly in the thread's own [attachmentsFolder] and has the
 * name j3 gives such a file. Worked out from the path alone, so a draft that is shown again after a restart has the
 * same chip.
 */
fun isPasted(a: Attachment, attachmentsFolder: Path): Boolean {
  val path = try { Path.of(a.path) } catch (_: Exception) { return false }
  return path.parent == attachmentsFolder && PASTED_NAME.matches(path.fileName?.toString().orEmpty())
}

private const val FACTS_TEXT_LIMIT = 2L * 1024 * 1024
private const val FIRST_LINE_LIMIT = 200

/**
 * [AttachmentFacts] of [a] as the disk has it now; null when the file is not there. The points of a picture are read
 * from its head: the picture is not decoded. The lines are counted for a text file of at most 2 MB. Reads the file:
 * not for the UI thread.
 */
fun readFacts(a: Attachment): AttachmentFacts? {
  val file = try { Path.of(a.path) } catch (_: Exception) { return null }
  val bytes = try { if (Files.isRegularFile(file)) Files.size(file) else return null } catch (_: Exception) { return null }
  if (a.kind == AttachmentKind.IMAGE) {
    val size = try {
      javax.imageio.ImageIO.createImageInputStream(file.toFile())?.use { input ->
        val readers = javax.imageio.ImageIO.getImageReaders(input)
        if (!readers.hasNext()) null
        else {
          val reader = readers.next()
          try {
            reader.input = input
            reader.getWidth(0) to reader.getHeight(0)
          }
          finally {
            reader.dispose()
          }
        }
      }
    }
    catch (_: Exception) {
      null
    }
    return AttachmentFacts(bytes, size?.first, size?.second, null, null)
  }
  if (!a.name.endsWith(".txt") || bytes > FACTS_TEXT_LIMIT) return AttachmentFacts(bytes, null, null, null, null)
  // One reading, of no more than the limit and one byte: a file that grew since it was asked for its size is not read whole.
  val text = try {
    val read = Files.newInputStream(file).use { it.readNBytes(FACTS_TEXT_LIMIT.toInt() + 1) }
    if (read.size > FACTS_TEXT_LIMIT) return AttachmentFacts(bytes, null, null, null, null)
    String(read, Charsets.UTF_8)
  }
  catch (_: Exception) {
    return AttachmentFacts(bytes, null, null, null, null)
  }
  val first = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.let { plain(it, FIRST_LINE_LIMIT, oneLine = true) }
  return AttachmentFacts(bytes, null, null, lineCount(text), first)
}

private const val THUMBNAIL_MAX_POINTS = 400_000_000L
private const val THUMBNAIL_READ_POINTS = 4_000_000L

/**
 * Every how many points of a picture of [width] by [height] are read for a small picture of [targetWidth] by
 * [targetHeight]: as few as still fill it, and so few that no more than four million points are read. Null for a picture that is not read at all: one with no size, or with
 * more points than any picture a person attaches.
 */
fun thumbnailSampling(width: Int, height: Int, targetWidth: Int, targetHeight: Int): Int? {
  if (width <= 0 || height <= 0 || width.toLong() * height > THUMBNAIL_MAX_POINTS) return null
  val fill = minOf(width / targetWidth.coerceAtLeast(1), height / targetHeight.coerceAtLeast(1)).coerceAtLeast(1)
  // A long and thin picture fills the frame at every point of its short side: it is thinned out until what is read is small.
  var sampling = fill
  // What is left of a side is counted as the reader counts it: rounded up, so one point stays one point.
  fun left(side: Int) = (side.toLong() + sampling - 1) / sampling
  while (left(width) * left(height) > THUMBNAIL_READ_POINTS) sampling++
  return sampling
}

/** The start of a text, as much as is drawn at once, and whether the text goes on after it ([cut]). */
data class TextPreview(val text: String, val cut: Boolean)

/** The first [maxLines] lines of [text], and of those at most [maxChars] characters. */
fun previewOf(text: String, maxLines: Int, maxChars: Int): TextPreview {
  var end = 0
  var lines = 0
  while (end < text.length && end < maxChars) {
    if (text[end] == '\n' && ++lines == maxLines) break
    end++
  }
  return TextPreview(text.substring(0, end), cut = end < text.length)
}

/** The lines of [text]. A line break at its end adds none. */
fun lineCount(text: String): Int {
  if (text.isEmpty()) return 0
  val breaks = text.count { it == '\n' }
  return if (text.endsWith("\n")) breaks else breaks + 1
}

/**
 * Whether a pasted text becomes a chip and not text in the box: more than [CHIP_LINES] lines, or more than
 * [LONG_PASTE] characters, as one line of a file that was made small has them.
 */
fun becomesTextChip(pasted: String): Boolean = lineCount(pasted) > CHIP_LINES || pasted.length > LONG_PASTE

/** What becomes of a long paste. */
enum class LongPaste {
  /** It was written to a file, and the file is attached. */
  CHIP,
  /** It goes into the box as text. */
  TEXT,
  /** It goes into the box as text, and a line says that it could not be made into a file. */
  TEXT_WITH_NOTE,
}

/**
 * What becomes of a long paste: a chip when the agent takes files and the file was written ([saved]). An agent that
 * takes no files gets it as text. A file that could not be written leaves the text in the box, with a line that
 * says so: a paste is never lost.
 */
fun longPaste(agentTakesFiles: Boolean, saved: Boolean): LongPaste = when {
  !agentTakesFiles -> LongPaste.TEXT
  saved -> LongPaste.CHIP
  else -> LongPaste.TEXT_WITH_NOTE
}

const val PASTE_HINT = "Pastes over 20 lines become a text chip. Images and copied files become attachments."

/** Checked again at the moment of sending; the first problem found, or null. Not for the UI thread. */
fun firstProblem(attachments: List<Attachment>): String? = attachmentsProblem(attachments)

private const val LONG_PASTE = 5_000
private const val CHIP_LINES = 20
