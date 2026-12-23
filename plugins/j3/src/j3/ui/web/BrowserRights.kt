package j3.ui.web

/** What a tab shows, in one value. [offered]: the origin that the user pressed open as a preview; null when they did not, or when the tab left it. */
internal data class Shown(val document: Long = 0, val address: String = "", val offered: String? = null) {
  /**
   * The engine is at [address]. A blank one changes nothing of [offered], nor does a new document at the address that is
   * shown already; another origin than [offered] ends it.
   */
  fun goesTo(document: Long, address: String): Shown =
    copy(document = document, address = address, offered = offered.takeIf { address.isBlank() || address == this.address || browserOrigin(address) == it })

  /** The user pressed the offer of [address] and this tab shows it already, or is on its way to its first page. */
  fun offeredAt(address: String): Shown = browserOrigin(address).let { origin ->
    if (this.address.isBlank() || browserOrigin(this.address) == origin) copy(offered = origin) else this
  }

  /** The page at [address] did not load: another origin than [offered] ends it. */
  fun failsAt(address: String): Shown = copy(offered = offered.takeIf { browserOrigin(address) == it })
}

/**
 * Whether a tab lets the agent of its thread use [address] without a question: a tab of the user that shows this origin of
 * this computer because they pressed open on it. An address that they typed never does, nor a tab that they took over.
 */
internal fun isPreviewOf(address: String, shown: Shown, control: BrowserControl, agentCreated: Boolean, web: Boolean, unavailable: Boolean): Boolean {
  val origin = browserOrigin(address) ?: return false
  return loopbackAddress(address) && !agentCreated && web && !unavailable && control != BrowserControl.USER &&
         shown.offered == origin && browserOrigin(shown.address) == origin
}
