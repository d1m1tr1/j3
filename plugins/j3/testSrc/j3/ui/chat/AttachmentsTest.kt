package j3.ui.chat

import j3.agents.Attachment
import j3.agents.AttachmentKind
import j3.agents.PromptCapabilities
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class AttachmentsTest {
  @TempDir
  lateinit var dir: Path

  private val all = PromptCapabilities(images = true, files = true)

  private fun file(name: String, bytes: Int = 10): Path = dir.resolve(name).also { Files.write(it, ByteArray(bytes)) }
  private fun refusal(check: AttachCheck) = (check as AttachCheck.Refused).reason

  @Test
  fun `an image and a file are taken, each as what it is`() {
    val image = file("shot.PNG")
    assertEquals(AttachCheck.Ok(Attachment(image.toString(), "shot.PNG", AttachmentKind.IMAGE, "image/png")), checkAttachment(image, emptyList(), all))
    for ((name, mime) in listOf("a.jpg" to "image/jpeg", "a.jpeg" to "image/jpeg", "a.gif" to "image/gif", "a.webp" to "image/webp")) {
      assertEquals(AttachCheck.Ok(Attachment(file(name).toString(), name, AttachmentKind.IMAGE, mime)), checkAttachment(dir.resolve(name), emptyList(), all))
    }
    val log = file("error.log")
    assertEquals(AttachCheck.Ok(Attachment(log.toString(), "error.log", AttachmentKind.FILE)), checkAttachment(log, emptyList(), all))
    // A picture in a format agents do not take as one goes as a file like any other.
    assertEquals(AttachmentKind.FILE, (checkAttachment(file("a.bmp"), emptyList(), all) as AttachCheck.Ok).attachment.kind)
  }

  @Test
  fun `an image over five megabytes is refused with its size, a file of that size is not`() {
    val big = file("big.png", 5 * 1024 * 1024 + 1)
    assertEquals("big.png is 5.0 MB. An image can be at most 5 MB.", refusal(checkAttachment(big, emptyList(), all)))
    assertEquals(AttachCheck.Ok::class, checkAttachment(file("ok.png", 5 * 1024 * 1024), emptyList(), all)::class)
    assertEquals(AttachCheck.Ok::class, checkAttachment(file("big.log", 5 * 1024 * 1024 + 1), emptyList(), all)::class)
  }

  @Test
  fun `the eleventh image is refused, an eleventh file is not`() {
    val ten = (1..10).map { Attachment("/x/$it.png", "$it.png", AttachmentKind.IMAGE, "image/png") }
    assertEquals("A message can carry at most 10 images.", refusal(checkAttachment(file("eleven.png"), ten, all)))
    assertEquals(AttachCheck.Ok::class, checkAttachment(file("notes.txt"), ten, all)::class)
    assertEquals(AttachCheck.Ok::class, checkAttachment(file("ten.png"), ten.drop(1), all)::class)
  }

  @Test
  fun `an image for an agent that takes none is refused when it is added`() {
    assertEquals("This agent does not take images, so shot.png was not attached.", refusal(checkAttachment(file("shot.png"), emptyList(), PromptCapabilities())))
    assertEquals(AttachCheck.Ok::class, checkAttachment(file("notes.txt"), emptyList(), PromptCapabilities())::class)
    assertEquals("This agent does not take files, so notes.txt was not attached.",
                 refusal(checkAttachment(dir.resolve("notes.txt"), emptyList(), PromptCapabilities(images = true, files = false))))
  }

  @Test
  fun `a missing file, a folder and a file that is already attached are refused`() {
    assertEquals("gone.png was not found.", refusal(checkAttachment(dir.resolve("gone.png"), emptyList(), all)))
    val folder = Files.createDirectories(dir.resolve("src"))
    assertEquals("src is a folder. Attach the files in it one by one.", refusal(checkAttachment(folder, emptyList(), all)))
    val log = file("error.log")
    val already = listOf(Attachment(log.toString(), "error.log", AttachmentKind.FILE))
    assertEquals("error.log is already attached.", refusal(checkAttachment(log, already, all)))
    // The same file by another spelling of its path.
    assertEquals("error.log is already attached.", refusal(checkAttachment(dir.resolve("src/../error.log"), already, all)))
  }

  @Test
  fun `a chip names the file, with its size when that is known`() {
    assertEquals("screenshot.png", attachmentChip(Attachment("/x/screenshot.png", "screenshot.png", AttachmentKind.IMAGE, "image/png"), null))
    assertEquals("error.log · 14 KB", attachmentChip(Attachment("/x/error.log", "error.log", AttachmentKind.FILE), 14 * 1024))
    assertEquals("a.bin · 2.5 MB", attachmentChip(Attachment("/x/a.bin", "a.bin", AttachmentKind.FILE), 5 * 512 * 1024))
    assertEquals("tiny · 12 B", attachmentChip(Attachment("/x/tiny", "tiny", AttachmentKind.FILE), 12))
  }

  @Test
  fun `at the moment of sending the first attachment that vanished or grew is named`() {
    val image = file("shot.png")
    val log = file("error.log")
    val attachments = listOf(
      (checkAttachment(image, emptyList(), all) as AttachCheck.Ok).attachment,
      (checkAttachment(log, emptyList(), all) as AttachCheck.Ok).attachment,
    )
    assertNull(firstProblem(attachments))
    assertNull(firstProblem(emptyList()))
    Files.write(image, ByteArray(6 * 1024 * 1024))
    assertEquals("shot.png is now 6.0 MB; an image can be at most 5 MB.", firstProblem(attachments))
    Files.write(image, ByteArray(3))
    Files.delete(log)
    assertEquals("error.log is no longer there.", firstProblem(attachments))
    Files.createDirectories(log)
    assertEquals("error.log is not a file any more.", firstProblem(attachments))
  }

  @Test
  fun `a long paste is offered as a file`() {
    assertEquals(false, offeredAsFile("x".repeat(5_000)))
    assertEquals(true, offeredAsFile("x".repeat(5_001)))
  }

  @Test
  fun `at the moment of sending more than ten images are refused, however they got there`() {
    val images = (1..11).map { (checkAttachment(file("$it.png"), emptyList(), all) as AttachCheck.Ok).attachment }
    assertNull(firstProblem(images.take(10) + (checkAttachment(file("notes.txt"), emptyList(), all) as AttachCheck.Ok).attachment))
    assertEquals("A message can carry at most 10 images; this one has 11.", firstProblem(images))
  }

  @Test
  fun `a file that cannot even be asked for its size is a named problem, not an exception`() {
    val image = j3.agents.Attachment("\u0000bad", "bad.png", AttachmentKind.IMAGE, "image/png")
    assertEquals("bad.png has a path that cannot be read.", firstProblem(listOf(image)))
  }
}
