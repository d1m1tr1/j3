package j3.ui.chat

import j3.agents.Attachment
import j3.agents.AttachmentKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MessagePicturesTest {
  private fun image(name: String) = Attachment("/t/$name", name, AttachmentKind.IMAGE, "image/png")
  private fun file(name: String) = Attachment("/t/$name", name, AttachmentKind.FILE)

  @Test
  fun `one picture is at most 240 wide and 160 high and keeps its shape`() {
    assertEquals(PictureBox(240, 62), messagePictureSize(1920, 496, 1))
    assertEquals(PictureBox(240, 135), messagePictureSize(1920, 1080, 1))
    // A tall picture: the height is what holds it.
    assertEquals(PictureBox(80, 160), messagePictureSize(1000, 2000, 1))
    assertEquals(PictureBox(240, 160), messagePictureSize(2400, 1600, 1))
  }

  @Test
  fun `each of several pictures is at most 120 high and 240 wide`() {
    assertEquals(PictureBox(150, 120), messagePictureSize(1500, 1200, 2))
    assertEquals(PictureBox(213, 120), messagePictureSize(1920, 1080, 3))
    assertEquals(PictureBox(240, 60), messagePictureSize(2400, 600, 2))
    assertEquals(PictureBox(60, 120), messagePictureSize(1000, 2000, 2))
  }

  @Test
  fun `a picture is never larger than it is`() {
    assertEquals(PictureBox(100, 40), messagePictureSize(100, 40, 1))
    assertEquals(PictureBox(100, 40), messagePictureSize(100, 40, 2))
    // Small on one side only: the other side is what makes it smaller.
    assertEquals(PictureBox(240, 10), messagePictureSize(480, 20, 1))
    assertEquals(PictureBox(16, 160), messagePictureSize(32, 320, 1))
  }

  @Test
  fun `a very wide or a very tall picture keeps one point at least, and a picture with no size has no box`() {
    assertEquals(PictureBox(240, 1), messagePictureSize(10_000, 10, 1))
    assertEquals(PictureBox(1, 120), messagePictureSize(10, 10_000, 2))
    assertEquals(null, messagePictureSize(0, 100, 1))
    assertEquals(null, messagePictureSize(100, -1, 1))
  }

  @Test
  fun `the attachments the picture tab opens are pictures, by the name of the file`() {
    for (name in listOf("a.png", "a.PNG", "a.jpg", "a.jpeg", "a.gif", "a.webp", "a.svg")) assertEquals(true, isMessagePicture(image(name)), name)
    // SVG goes to the agent as a file. It is a picture the tab opens all the same.
    assertEquals(true, isMessagePicture(file("drawing.svg")))
    for (name in listOf("build.log", "a.bmp", "png", ".png", "a.png.txt", "a.tiff")) assertEquals(false, isMessagePicture(file(name)), name)
    // The file is what is read: its name on the disk says the kind, not the name that is shown.
    assertEquals(false, isMessagePicture(Attachment("/t/notes.txt", "shot.png", AttachmentKind.IMAGE, "image/png")))
    assertEquals(true, isMessagePicture(Attachment("/t/shot.png", "Pasted image", AttachmentKind.IMAGE, "image/png")))
    assertEquals(false, isMessagePicture(Attachment("", "shot.png", AttachmentKind.IMAGE)))
  }

  @Test
  fun `pictures come first and the other files keep their names after them, each in its order`() {
    val all = listOf(file("build.log"), image("before.png"), file("notes.txt"), image("after.png"))
    assertEquals(MessageAttachments(listOf(image("before.png"), image("after.png")), listOf(file("build.log"), file("notes.txt"))), messageAttachments(all))
    assertEquals(MessageAttachments(emptyList(), emptyList()), messageAttachments(emptyList()))
  }

  @Test
  fun `a picture is decoded at the size it is shown at times the scale of the screen, and never above its own size`() {
    assertEquals(PictureBox(480, 124), messagePicturePixels(PictureBox(240, 62), 2f, 1920, 496))
    assertEquals(PictureBox(240, 62), messagePicturePixels(PictureBox(240, 62), 1f, 1920, 496))
    assertEquals(PictureBox(100, 40), messagePicturePixels(PictureBox(100, 40), 2f, 100, 40))
    assertEquals(PictureBox(360, 93), messagePicturePixels(PictureBox(240, 62), 1.5f, 1920, 496))
    // A scale that is no scale counts as one.
    assertEquals(PictureBox(240, 62), messagePicturePixels(PictureBox(240, 62), 0f, 1920, 496))
  }

  @Test
  fun `the name of a picture for a screen reader`() {
    assertEquals("Picture pasted-1796898485137-8.png", messagePictureName("pasted-1796898485137-8.png"))
  }
}
