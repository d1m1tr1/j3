package j3.ui.web

import com.intellij.openapi.components.service
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import j3.agents.MAX_IMAGE_BYTES
import j3.ownerOnly
import j3.sessions.QUOTE_MAX_CHARS
import j3.sessions.ThreadQuote
import j3.sessions.ThreadSessions
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.plainLine
import j3.ui.chat.ComposerRequests
import j3.ui.chat.addQuote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.image.BufferedImage
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID
import javax.imageio.ImageIO

/*
 * What a page gives to the next message of the tab's thread. All of it is of the page: a text goes as a quote that says so, a
 * link as its address, a picture as a file. It fills the message box and sends nothing.
 */

/** The most characters of the title of a page in the head of its quote. */
private const val TITLE_CHARS = 120

/** Whether the message box of [thread] takes something: it is there, and it is neither settled nor archived. */
internal fun takesMessages(thread: J3Thread?): Boolean = thread != null && thread.state != ThreadState.SETTLED && thread.archivedAt == null

/**
 * [text] of the page called [title] as a quoted block [id] for the box of [thread], headed by the title and the host, or by the
 * path of the file in place of an [address]. Null without words, and for a thread that takes none.
 */
internal fun pageQuote(id: String, thread: J3Thread?, title: String, address: String, text: String): ThreadQuote? {
  if (thread == null || !takesMessages(thread) || text.isBlank()) return null
  val name = oneLine(title).let { if (it.length <= TITLE_CHARS) it else it.take(TITLE_CHARS).dropLastWhile(Char::isHighSurrogate) + "…" }
  val head = listOf(name, browserSite(address) ?: oneLine(address)).filter { it.isNotEmpty() }.joinToString(" · ")
  val words = text.take(QUOTE_MAX_CHARS + 2).lineSequence().joinToString("\n", transform = ::plainLine)
  return ThreadQuote(id, thread.id, head, 0, words, fromProject = thread.projectPath, plain = true)
}

/** The name of a picture of the page at [address], or of the file at that path: letters, digits, dots and dashes only. */
internal fun shotName(address: String): String =
  (browserSite(address) ?: address.substringAfterLast('/')).map { if (it.isLetterOrDigit() || it == '.' || it == '_') it else '-' }.joinToString("")
    .replace(Regex("-+"), "-").trim('-', '.').take(80).ifEmpty { "page" } + ".png"

/**
 * [png] with at most [most] bytes, as a message can carry it: a picture that is larger is drawn smaller, until it fits. What
 * is no picture stays, and the message box says what it has against it.
 */
internal fun messagePicture(png: ByteArray, most: Long = MAX_IMAGE_BYTES): ByteArray {
  if (png.size <= most) return png
  val whole = try { ImageIO.read(png.inputStream()) } catch (_: IOException) { null } ?: return png
  var size = png.size
  var part = 1.0
  while (true) {
    // The bytes follow the area, nearly.
    part *= minOf(0.9, kotlin.math.sqrt(most.toDouble() / size))
    val image = BufferedImage((whole.width * part).toInt().coerceAtLeast(1), (whole.height * part).toInt().coerceAtLeast(1), BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC)
    g.setRenderingHint(java.awt.RenderingHints.KEY_RENDERING, java.awt.RenderingHints.VALUE_RENDER_QUALITY)
    g.drawImage(whole, 0, 0, image.width, image.height, null)
    g.dispose()
    val less = java.io.ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    if (less.size <= most || image.width == 1 && image.height == 1) return less
    size = less.size
  }
}

/** Keeps [png] in a new folder that only the user can read, until j3 ends: the message box takes a copy of its own when it is drawn. */
internal suspend fun shotFile(png: ByteArray, address: String): Path = withContext(Dispatchers.IO) {
  val folder = Files.createTempDirectory("j3-page", *ownerOnly(Path.of(System.getProperty("java.io.tmpdir")), folder = true))
  val file = Files.createFile(folder.resolve(shotName(address)), *ownerOnly(folder, folder = false))
  // The last one named is the first to go.
  folder.toFile().deleteOnExit()
  file.toFile().deleteOnExit()
  Files.write(file, png, WRITE)
}

/** Puts parts of a page into the message box of the tab's own [thread], whichever thread is open, and brings that one to the front. */
internal class PageToMessage(
  private val thread: () -> J3Thread?, private val quote: (ThreadQuote) -> Boolean, private val words: (String) -> Unit, private val file: (Path) -> Unit, private val open: () -> Unit,
) {
  /** What the thread takes is looked at for each: it can be settled while a menu is open. */
  fun takes(): Boolean = takesMessages(thread())

  fun text(title: String, address: String, text: String): Boolean =
    done(pageQuote(UUID.randomUUID().toString(), thread(), title, address, text)?.let(quote) == true)

  fun link(url: String): Boolean = done(takes().also { if (it) words(url) })

  suspend fun picture(png: ByteArray, address: String): Boolean {
    if (!takes()) return false
    val kept = shotFile(withContext(Dispatchers.Default) { messagePicture(png) }, address)
    return done(takes().also { if (it) file(kept) })
  }

  private fun done(added: Boolean): Boolean = added.also { if (it) open() }
}

/** The thread [id] while something can be done with it: one that is being deleted takes nothing any more. */
internal fun threadThere(id: String): J3Thread? = ThreadSessions.getInstance().let { it.store.get(id)?.takeUnless { _ -> it.isDeleting(id) } }

/** The message box of the thread [threadId] in the app. A quote that finds no room says so by itself. */
internal fun pageToMessage(project: Project, threadId: String): PageToMessage = PageToMessage(
  thread = { threadThere(threadId) },
  quote = ::addQuote,
  words = { ComposerRequests.keepWords(threadId, it) },
  file = { ComposerRequests.keepDropped(threadId, listOf(it)) },
  open = { if (!project.isDisposed) project.service<j3.ui.ThreadsController>().actions.open(threadId) },
)

/** Puts the picture [png] on the clipboard, with all of its pixels. */
internal suspend fun copyPicture(png: ByteArray) {
  val picture = withContext(Dispatchers.Default) { ImageIO.read(png.inputStream()) } ?: return
  CopyPasteManager.getInstance().setContents(PictureOnClipboard(picture))
}

internal class PictureOnClipboard(private val picture: BufferedImage) : Transferable {
  override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DataFlavor.imageFlavor)
  override fun isDataFlavorSupported(flavor: DataFlavor) = flavor == DataFlavor.imageFlavor
  override fun getTransferData(flavor: DataFlavor): Any = if (isDataFlavorSupported(flavor)) picture else throw UnsupportedFlavorException(flavor)
}
