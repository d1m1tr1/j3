package j3.ui.web

/**
 * What a tab shows, in one value. [offered]: the origin that the user typed or pressed; null when they did not, or when the
 * tab left it. [asked]: the address that they typed or pressed and that is on its way.
 */
internal data class Shown(val document: Long = 0, val address: String = "", val offered: String? = null, val asked: String? = null) {
  /** The user goes to [address]. It counts when the tab arrives there. */
  fun goesBy(address: String): Shown = copy(asked = address)

  /**
   * The engine is at [address]. The origin of [asked]: it is [offered] from now on. Another origin than [offered] ends that
   * one; a blank address changes neither, nor does a new document at the address that is shown already.
   * [fresh]: a new page is there, and not the old one that changed its address.
   */
  fun goesTo(document: Long, address: String, fresh: Boolean = false): Shown {
    val next = copy(document = document, address = address)
    val origin = browserOrigin(address)
    return when {
      address.isBlank() -> next
      origin != null && origin == asked?.let(::browserOrigin) -> next.copy(offered = origin, asked = null)
      address == this.address && !fresh -> next
      // The page that is still there moves on its own origin: what the user asked for comes after it.
      else -> next.copy(offered = offered.takeIf { it == origin }, asked = asked.takeIf { !fresh && origin != null && origin == browserOrigin(this.address) })
    }
  }

  /** The page at [address] did not load. The origin of [asked] counts as reached, so that a server that comes back is still the user's. */
  fun failsAt(address: String): Shown = browserOrigin(address).let { origin ->
    if (origin != null && origin == asked?.let(::browserOrigin)) copy(offered = origin, asked = null)
    else copy(offered = offered.takeIf { it == origin })
  }

  /** Nothing is on its way any more. */
  fun arrived(): Shown = copy(asked = null)

  /** The page was not let to [address]: it is not on its way any more. */
  fun refusedAt(address: String): Shown =
    if (asked != null && browserOrigin(asked) == browserOrigin(address)) arrived() else this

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
