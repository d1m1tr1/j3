package j3.ui.web

/** What a page is, in the order in which it is looked for. [NEW]: nothing is there yet, or the text over it is being changed. */
internal enum class PageMark { NEW, FILE, CERTIFICATE, LOADING, NO_ANSWER, THIS_COMPUTER, SECURE, NOT_SECURE }

/** The first that is true, in the order of the spec. [edited]: the text differs from the page's address, and the mark would speak for the new text. */
internal fun pageMark(state: BrowserState, file: Boolean, edited: Boolean): PageMark = when {
  edited || state.address.isBlank() -> PageMark.NEW
  file -> PageMark.FILE
  state.certificate -> PageMark.CERTIFICATE
  state.loading -> PageMark.LOADING
  state.unavailable -> PageMark.NO_ANSWER
  // j3 answers for its own host by itself: there is no server and no certificate.
  !state.loaded || browserUrl(state.address)?.let { localHtmlHost("." + java.net.URI(it).host) } == true -> PageMark.NEW
  loopbackAddress(state.address) -> PageMark.THIS_COMPUTER
  state.address.startsWith("https://", ignoreCase = true) -> PageMark.SECURE
  else -> PageMark.NOT_SECURE
}

/** What a press on the icon tells. */
internal data class PageCard(val title: String, val text: String, val rows: List<Pair<String, String>>, val link: CardLink?)

internal enum class CardLink { SYSTEM_BROWSER, SHOW_IN_FILES, TRY_AGAIN }

/** The card of [mark] for the page at [address], or of the file at the path [file]; null for a new tab and while a page loads. */
internal fun pageCard(mark: PageMark, address: String, file: String?, privateTab: Boolean): PageCard? {
  val site = browserSite(address).orEmpty()
  fun web(key: String) = PageCard(
    browserWord("card.$key"), browserWord("card.$key.text"),
    listOf(browserWord("card.site") to site, browserWord("card.signins") to browserWord(if (privateTab) "card.signins.private" else "card.signins.kept")), null)
  return when (mark) {
    PageMark.NEW, PageMark.LOADING -> null
    PageMark.SECURE -> web("secure")
    PageMark.NOT_SECURE -> web("open")
    PageMark.THIS_COMPUTER -> web("computer")
    PageMark.CERTIFICATE -> PageCard(browserWord("card.certificate"), browserWord("card.certificate.text", site), emptyList(), CardLink.SYSTEM_BROWSER)
    PageMark.NO_ANSWER -> PageCard(browserWord("card.down"), browserWord("card.down.text", site), emptyList(), CardLink.TRY_AGAIN)
    PageMark.FILE -> PageCard(browserWord("card.file"), browserWord("card.file.text"), listOf(browserWord("card.file.path") to file.orEmpty()), CardLink.SHOW_IN_FILES)
  }
}

/** The words that stand before the host while the bar has room for them; null for a mark whose icon is enough. */
internal fun markWords(mark: PageMark): String? = when (mark) {
  PageMark.NOT_SECURE -> browserWord("card.open")
  PageMark.CERTIFICATE -> browserWord("card.certificate")
  PageMark.NO_ANSWER -> browserWord("card.down")
  PageMark.NEW, PageMark.FILE, PageMark.LOADING, PageMark.THIS_COMPUTER, PageMark.SECURE -> null
}

/** What the screen reader says for the icon of [mark]. */
internal fun markSaid(mark: PageMark): String = browserWord(when (mark) {
  PageMark.NEW -> "address.empty"
  PageMark.FILE -> "card.file"
  PageMark.CERTIFICATE -> "said.certificate"
  PageMark.LOADING -> "said.loading"
  PageMark.NO_ANSWER -> "said.down"
  PageMark.THIS_COMPUTER -> "card.computer"
  PageMark.SECURE -> "card.secure"
  PageMark.NOT_SECURE -> "card.open"
})

/** The sentence behind the bar for a page that did not answer. */
internal fun downWords(address: String): String = browserWord("down.text", browserSite(address) ?: browserWord("down.address"))

/** What the screen reader says by itself when the tab goes from [before] to [now]: a page that could not be opened, or that the user has the tab. Once for each change. */
internal fun browserSaid(before: BrowserState, now: BrowserState): String? = when {
  now.control == BrowserControl.USER && before.control != now.control -> browserWord("control.user")
  !now.unavailable && !now.certificate -> null
  before.address == now.address && before.unavailable == now.unavailable && before.certificate == now.certificate -> null
  now.certificate -> browserWord("said.certificate")
  else -> downWords(now.address)
}
