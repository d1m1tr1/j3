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
  fun `a file that was copied into the thread is already attached by its first place too`() {
    val log = file("error.log")
    val already = listOf(Attachment("/h/threads/t1/attachments/copied-1-1/error.log", "error.log", AttachmentKind.FILE, source = log.toString()))
    assertEquals("error.log is already attached.", refusal(checkAttachment(log, already, all)))
  }

  @Test
  fun `a copy has the bytes and the name of its file, and a file over the cap leaves no copy`() {
    val shot = file("shot.png", 100).also { Files.write(it, ByteArray(100) { n -> n.toByte() }) }
    val folder = Files.createDirectories(dir.resolve("t1/attachments/copied-1-1"))
    val copy = copyAttached(shot, folder, cap = 100)
    assertEquals(folder.resolve("shot.png"), copy)
    org.junit.jupiter.api.Assertions.assertArrayEquals(Files.readAllBytes(shot), Files.readAllBytes(copy!!))
    val other = Files.createDirectories(dir.resolve("t1/attachments/copied-1-2"))
    assertNull(copyAttached(file("big.bin", 101), other, cap = 100))
    assertEquals(false, Files.exists(other.resolve("big.bin")))
  }

  @Test
  fun `a copy never takes the place of a file that is there, and leaves it as it was`() {
    val shot = file("shot.png", 10)
    val folder = Files.createDirectories(dir.resolve("t1/attachments/copied-1-1"))
    val there = folder.resolve("shot.png").also { Files.writeString(it, "the first copy") }
    org.junit.jupiter.api.assertThrows<java.nio.file.FileAlreadyExistsException> { copyAttached(shot, folder, cap = 100) }
    assertEquals("the first copy", Files.readString(there))
  }

  @Test
  fun `the chip of a file that is not copied says so`() {
    assertEquals(ChipText("trace.log", "120.0 MB · not copied"), attachmentChip(plain("/x/trace.log"), AttachmentFacts(120L * 1024 * 1024, null, null, null, null), pasted = false, copied = false))
    assertEquals(ChipText("trace.log", "not copied"), attachmentChip(plain("/x/trace.log"), null, pasted = false, copied = false))
  }

  @Test
  fun `only a path below j3's folder is read by itself`() {
    val home = Path.of("/h/.j3")
    assertEquals(true, readsByItself("/h/.j3/threads/t1/attachments/copied-1-1/shot.png", home))
    assertEquals(false, readsByItself("/h/Desktop/shot.png", home))
    assertEquals(false, readsByItself("/h/.j3/../Desktop/shot.png", home))
    assertEquals(false, readsByItself("/h/.j3-dev/shot.png", home))
    assertEquals(false, readsByItself("/h/.j3", home))
    assertEquals(false, readsByItself("threads/t1/shot.png", home))
    assertEquals(false, readsByItself("", home))
    assertEquals(false, readsByItself("\u0000", home))
    assertEquals(false, readsByItself("/h/.j3/shot.png", null))
  }

  @Test
  fun `a file in j3's folder is read by itself only with no link on the way down to it`() {
    val home = Files.createDirectories(dir.resolve("home"))
    val folder = Files.createDirectories(home.resolve("threads/t1/attachments"))
    val file = Files.createDirectories(folder.resolve("copied-1-1")).resolve("shot.png").also { Files.write(it, ByteArray(3)) }
    assertEquals(true, plainBelow(file.toString(), home))
    val out = Files.createDirectories(dir.resolve("Desktop"))
    Files.write(out.resolve("x.png"), ByteArray(3))
    Files.createSymbolicLink(folder.resolve("linked"), out)
    Files.createSymbolicLink(folder.resolve("link.png"), out.resolve("x.png"))
    assertEquals(false, plainBelow(folder.resolve("linked/x.png").toString(), home))
    assertEquals(false, plainBelow(folder.resolve("link.png").toString(), home))
    // Two dots after a link lead where the link leads: such a path is not taken.
    assertEquals(false, plainBelow(folder.resolve("linked/../copied-1-1/shot.png").toString(), home))
    assertEquals(false, plainBelow(out.resolve("x.png").toString(), home))
    assertEquals(false, plainBelow(folder.resolve("gone.png").toString(), home))
  }

  @Test
  fun `the chip of a file outside j3's folder says that it is not read, and after Read once what was found`() {
    val chip = ChipText("shot.png", "PNG")
    assertEquals("Outside j3 · not read", outsideDetail(chip, read = false, facts = null))
    assertEquals("Cannot be read", outsideDetail(chip, read = true, facts = null))
    assertEquals("PNG", outsideDetail(chip, read = true, facts = AttachmentFacts(3, null, null, null, null)))
  }

  @Test
  fun `the tip of a picture outside j3 names its folder, the home as a tilde`() {
    assertEquals("In ~/Desktop, outside j3. j3 reads it only when you press, and keeps no copy.", outsideTip("/Users/me/Desktop/shot.png", "/Users/me"))
    assertEquals("In /Volumes/Work/shots, outside j3. j3 reads it only when you press, and keeps no copy.", outsideTip("/Volumes/Work/shots/a.png", "/Users/me"))
    assertEquals("In /Users/meg, outside j3. j3 reads it only when you press, and keeps no copy.", outsideTip("/Users/meg/a.png", "/Users/me"))
    assertEquals("Outside j3. j3 reads it only when you press, and keeps no copy.", outsideTip("\u0000", "/Users/me"))
  }

  private val folder = java.nio.file.Path.of("/h/drafts/t1/attachments")
  private fun image(path: String, mime: String? = "image/png") = Attachment(path, path.substringAfterLast('/'), AttachmentKind.IMAGE, mime)
  private fun plain(path: String) = Attachment(path, path.substringAfterLast('/'), AttachmentKind.FILE)

  @Test
  fun `the chip of a picture says its kind, its size in points and in bytes, and a pasted one is called so`() {
    val facts = AttachmentFacts(bytes = 214 * 1024, width = 1280, height = 720, lines = null, firstLine = null)
    assertEquals(ChipText("Pasted image", "PNG · 1280×720 · 214 KB"), attachmentChip(image("/h/drafts/t1/attachments/pasted-17-1.png"), facts, pasted = true))
    assertEquals(ChipText("screenshot.png", "PNG · 1280×720 · 214 KB"), attachmentChip(image("/x/screenshot.png"), facts, pasted = false))
    assertEquals(ChipText("photo.jpeg", "JPEG · 12 B"), attachmentChip(image("/x/photo.jpeg", "image/jpeg"), AttachmentFacts(12, null, null, null, null), pasted = false))
    // Nothing is known yet, or the file is gone: what is not known is left out.
    assertEquals(ChipText("Pasted image", "PNG"), attachmentChip(image("/x/pasted-1-1.png"), null, pasted = true))
    assertEquals(ChipText("a.webp", "WEBP"), attachmentChip(image("/x/a.webp", null), null, pasted = false))
  }

  @Test
  fun `the chip of a pasted text says its lines and shows its first line, and any other file its name and size`() {
    val text = plain("/h/drafts/t1/attachments/pasted-17-2.txt")
    assertEquals(ChipText("Pasted text · 42 lines", "at j3.ui.chat.Composer.paste(Composer.kt:119)"),
                 attachmentChip(text, AttachmentFacts(2_000, null, null, 42, "at j3.ui.chat.Composer.paste(Composer.kt:119)"), pasted = true))
    assertEquals(ChipText("Pasted text · 1 line", ""), attachmentChip(text, AttachmentFacts(9_000, null, null, 1, null), pasted = true))
    assertEquals(ChipText("Pasted text", ""), attachmentChip(text, null, pasted = true))
    assertEquals(ChipText("error.log", "14 KB"), attachmentChip(plain("/x/error.log"), AttachmentFacts(14 * 1024, null, null, 350, "NullPointerException"), pasted = false))
    assertEquals(ChipText("a.bin", "2.5 MB"), attachmentChip(plain("/x/a.bin"), AttachmentFacts(5 * 512 * 1024, null, null, null, null), pasted = false))
    assertEquals(ChipText("tiny", ""), attachmentChip(plain("/x/tiny"), null, pasted = false))
  }

  @Test
  fun `a pasted file is one j3 wrote into the thread's own folder of attachments under its own name`() {
    assertEquals(true, isPasted(image("/h/drafts/t1/attachments/pasted-1795699441965-3.png"), folder))
    assertEquals(true, isPasted(plain("/h/drafts/t1/attachments/pasted-1795699441965-12.txt"), folder))
    // Another folder, a folder under it, another name, another ending.
    assertEquals(false, isPasted(plain("/elsewhere/pasted-1-1.txt"), folder))
    assertEquals(false, isPasted(plain("/h/drafts/t1/attachments/sub/pasted-1-1.txt"), folder))
    assertEquals(false, isPasted(plain("/h/drafts/t1/attachments/pasted-notes.txt"), folder))
    assertEquals(false, isPasted(plain("/h/drafts/t1/attachments/pasted-1-1.log"), folder))
    assertEquals(false, isPasted(plain("/h/drafts/t1/attachments/../attachments/x/pasted-1-1.txt"), folder))
  }

  @Test
  fun `the facts of a file are read from the file - bytes, the points of a picture, the lines of a text and its first line that says something`() {
    val picture = dir.resolve("shot.png")
    javax.imageio.ImageIO.write(java.awt.image.BufferedImage(40, 30, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", picture.toFile())
    val shot = readFacts(image(picture.toString()))!!
    assertEquals(AttachmentFacts(Files.size(picture), 40, 30, null, null), shot)
    val text = dir.resolve("pasted-1-1.txt")
    Files.writeString(text, "\n  \n   at j3.Composer.paste(Composer.kt:119)  \nsecond\nthird\n")
    assertEquals(AttachmentFacts(Files.size(text), null, null, 5, "at j3.Composer.paste(Composer.kt:119)"), readFacts(plain(text.toString())))
    // A picture that is none, and a file that is gone.
    val broken = dir.resolve("broken.png")
    Files.writeString(broken, "not a picture")
    assertEquals(AttachmentFacts(13, null, null, null, null), readFacts(image(broken.toString())))
    assertNull(readFacts(plain(dir.resolve("gone.txt").toString())))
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
  fun `a paste of more than 20 lines, or of more than 5000 characters, becomes a text chip`() {
    fun lines(n: Int, end: String = "\n") = (1..n).joinToString(end) { "line $it" }
    assertEquals(false, becomesTextChip(lines(20)))
    assertEquals(true, becomesTextChip(lines(21)))
    // A line break at the end adds no line.
    assertEquals(false, becomesTextChip(lines(20) + "\n"))
    assertEquals(false, becomesTextChip(lines(20, "\r\n") + "\r\n"))
    assertEquals(true, becomesTextChip(lines(21, "\r\n")))
    // One long line, as a file that was made small has it.
    assertEquals(false, becomesTextChip("x".repeat(5_000)))
    assertEquals(true, becomesTextChip("x".repeat(5_001)))
    assertEquals(false, becomesTextChip(""))
    assertEquals(42, lineCount((1..42).joinToString("\n") { "l" } + "\n"))
    assertEquals(0, lineCount(""))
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

  @Test
  fun `a picture is read for its chip at a part of its points, and one with too many points is not read`() {
    assertEquals(1, thumbnailSampling(96, 68, 96, 68))
    assertEquals(1, thumbnailSampling(100, 100, 96, 68))
    assertEquals(10, thumbnailSampling(1280, 720, 96, 68))
    assertEquals(104, thumbnailSampling(10_000, 10_000, 96, 68))
    assertEquals(1, thumbnailSampling(4_000, 20, 96, 68))
    // Long and thin: read at a part of its points all the same, so what is read stays small.
    assertEquals(5, thumbnailSampling(1_000_000, 100, 96, 68))
    assertEquals(10, thumbnailSampling(4_000_000, 100, 96, 68))
    // One point wide: what is left of the short side is one point, not none.
    assertEquals(100, thumbnailSampling(1, 400_000_000, 96, 68))
    assertEquals(100, thumbnailSampling(400_000_000, 1, 96, 68))
    assertNull(thumbnailSampling(30_000, 30_000, 96, 68))
    assertNull(thumbnailSampling(0, 10, 96, 68))
  }

  @Test
  fun `what is shown of a pasted text is its start, and it says when there is more`() {
    assertEquals(TextPreview("a\nb", cut = false), previewOf("a\nb", maxLines = 3, maxChars = 100))
    assertEquals(TextPreview("1\n2\n3", cut = true), previewOf("1\n2\n3\n4\n5", maxLines = 3, maxChars = 100))
    assertEquals(TextPreview("x".repeat(10), cut = true), previewOf("x".repeat(500), maxLines = 3, maxChars = 10))
    assertEquals(TextPreview("", cut = false), previewOf("", maxLines = 3, maxChars = 10))
  }

  @Test
  fun `the lines of a text are counted only when the whole of it was read within the limit`() {
    val big = dir.resolve("pasted-1-9.txt")
    Files.writeString(big, "line\n".repeat(600_000))
    assertEquals(AttachmentFacts(Files.size(big), null, null, null, null), readFacts(plain(big.toString())))
  }
}
