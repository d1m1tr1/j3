package j3.ui.web

/**
 * What a tab shows, in one value. [offered]: the origin that the user typed or pressed; null when they did not, or when the
 * tab left it. [asked]: the address that they typed or pressed and that is on its way. [moving]: a page is on its way, by
 * whomever, and it is not there yet.
 */
internal data class Shown(
  val document: Long = 0, val address: String = "", val offered: String? = null, val asked: String? = null, val moving: Boolean = false,
) {
  /** The user goes to [address]. It counts when the tab arrives there. */
  fun goesBy(address: String): Shown = copy(asked = address, moving = true)

  /**
   * The engine is at [address]. The origin of [asked]: it is [offered] from now on. Another origin than [offered] ends that
   * one; a blank address changes neither, nor does a new document at the address that is shown already.
   * [fresh]: a new page is there, and not the old one that changed its address.
   */
  fun goesTo(document: Long, address: String, fresh: Boolean = false): Shown {
    // A new document under the address of the old page: the next page begins.
    val begins = address == this.address && address.isNotBlank() && document > this.document
    val next = copy(document = document, address = address, moving = !fresh && (moving || begins))
    val origin = browserOrigin(address)
    return when {
      address.isBlank() -> next
      origin != null && origin == asked?.let(::browserOrigin) -> next.copy(offered = origin, asked = null, moving = false)
      address == this.address && !fresh -> next
      // The page that is still there moves on its own origin: what the user asked for comes after it.
      else -> next.copy(offered = offered.takeIf { it == origin }, asked = asked.takeIf { !fresh && origin != null && origin == browserOrigin(this.address) })
    }
  }

  /** The page at [address] did not load. The origin of [asked] counts as reached, so that a server that comes back is still the user's. */
  fun failsAt(address: String): Shown = browserOrigin(address).let { origin ->
    if (origin != null && origin == asked?.let(::browserOrigin)) copy(offered = origin, asked = null, moving = false)
    // What the user asked for since is still on its way.
    else copy(offered = offered.takeIf { it == origin }, moving = moving && asked != null)
  }

  /** Nothing is on its way any more. */
  fun arrived(): Shown = copy(asked = null, moving = false)

  /** The page was not let to [address]: it is not on its way any more. */
  fun refusedAt(address: String): Shown =
    if (asked == null || browserOrigin(asked) == browserOrigin(address)) arrived() else this

  /** The server of the asked address leads the page on to [address], within its own origin. */
  fun ledTo(from: String, address: String): Shown =
    if (asked != null && samePage(asked, from) && browserOrigin(address) == browserOrigin(from)) copy(asked = address) else this

  /** The user pressed the offer of [address] and this tab shows it already, or is on its way to its first page. */
  fun offeredAt(address: String): Shown = browserOrigin(address).let { origin ->
    when {
      this.address.isBlank() -> goesBy(address)
      browserOrigin(this.address) == origin -> copy(offered = origin)
      else -> this
    }
  }
}

/**
 * Whether a tab lets the agents of its thread use [address] without the question for a private address: it shows this origin
 * because the user typed or pressed it. Who made the tab and who controls it play no part. Where a page or an agent went by
 * itself never counts.
 */
internal fun isPreviewOf(address: String, shown: Shown, web: Boolean, unavailable: Boolean): Boolean {
  val origin = browserOrigin(address) ?: return false
  return privateAddress(address) && web && !unavailable && shown.offered == origin && browserOrigin(shown.address) == origin
}

/** Whether both are the same request: the host in every spelling, an empty path as `/`, and without the part of the page. */
private fun samePage(one: String, other: String): Boolean {
  fun request(address: String): Triple<String, String, String?>? {
    val uri = java.net.URI(browserUrl(address) ?: return null)
    // The engine writes an apostrophe in a query by its number.
    return Triple(browserOrigin(address) ?: return null, uri.normalize().rawPath.orEmpty().ifEmpty { "/" }, uri.rawQuery?.replace("'", "%27"))
  }
  return request(one)?.let { it == request(other) } == true
}

/**
 * Whether a tab that an agent made may load [url] because the user asked for it and it is on its way: only the main page, by
 * GET, and exactly that address. The old page still runs then, and gets nothing else of it.
 */
internal fun onItsWay(url: String, mainPage: Boolean, get: Boolean, shown: Shown): Boolean =
  mainPage && get && shown.asked != null && samePage(shown.asked, url)

/** What Enter in the address does. */
internal enum class EnterDoes { RELOAD, REFUSE, GO, NEW_TAB }

/** What Enter does with [text] over the [page] that the bar names: its address, or with [file] the path of the file that it is from. */
internal fun enterDoes(text: String, page: String, file: Boolean): EnterDoes = when {
  text.isNotBlank() && text.trim() == page -> EnterDoes.RELOAD
  browserAddress(text) == null -> EnterDoes.REFUSE
  // A page from a file cannot leave its file.
  file -> EnterDoes.NEW_TAB
  else -> EnterDoes.GO
}

/** Whether Resume must ask before the agent gets the page. [address] is where the tab is, or where it failed to go. [mayUse]: the user typed, pressed or allowed it. */
internal fun resumeAsks(address: String, web: Boolean, mayUse: Boolean): Boolean =
  web && address.isNotBlank() && privateAddress(address) && !mayUse

/** What was there when Resume was pressed: when it differs after the answer, nothing is given. */
internal data class ResumeMark(val document: Long, val origin: String?, val version: Long, val segment: Int)
