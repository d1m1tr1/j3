package j3.ui.files

import com.intellij.openapi.actionSystem.DataKey
import j3.sessions.ThreadQuote

/*
 * A selected passage of a PDF quoted into a message (board `Viewers`, section 2: "a selected passage can be
 * quoted"). It goes the way a selection of the other read-only tabs goes: `Add Selection to Message`, in the menu of
 * the pages and on its key, into the message box of the file's thread. Since a PDF has no lines to pin, it goes as a
 * quoted block, as a list of usages does, headed by the file and the page.
 */

/** The passage selected on a page of a PDF: the [page], counted from 0, and its [text] as the page reads. */
data class PdfPassage(val page: Int, val text: String)

/** What the pages of a PDF tab give the actions: the selected passage, when there is one. */
val PDF_PASSAGE: DataKey<PdfPassage> = DataKey.create("j3.PdfPassage")

/** The menu of the pages of a PDF tab: Copy, and Add Selection to Message. */
const val PDF_POPUP_GROUP: String = "j3.PdfPopupMenu"

/** The head of the block of a passage of the file [name] on page [page] (counted from 1): `spec.pdf · page 2`. */
fun pdfQuoteHead(name: String, page: Int): String = j3.sessions.quoteHead("$name · page $page", 0, plain = true)

/**
 * The [passage] of the PDF [name] as a quoted block [id] for the box of the thread of the file ([owner]): of that
 * thread's project, of no turn, at most as long as other blocks. Null without a thread, for a [settled] thread, whose
 * box sends nothing, or without words.
 */
fun pdfPassageQuote(id: String, owner: Owner?, name: String, passage: PdfPassage, settled: Boolean = false): ThreadQuote? {
  val threadId = owner?.threadId ?: return null
  if (settled || passage.text.isBlank()) return null
  return ThreadQuote(id, threadId, pdfQuoteHead(name, passage.page + 1), 0, passage.text.take(j3.sessions.QUOTE_MAX_CHARS + 2), fromProject = owner.project, plain = true)
}
