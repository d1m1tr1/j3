package j3.ui.web

import java.net.URI

/** The parts of an address that are drawn: [before] (the folder of a file) and [after] are dim, [strong] is the host with its port, or the file's name. */
internal data class AddressText(val before: String, val strong: String, val after: String)

private const val CUT = "…"

/**
 * What is drawn of [address] while it is not edited: no scheme, no `www.` before a name with a dot, and no path that is
 * only `/`. A page from a file is drawn by its path [localFile]. What is not an address is drawn as it is.
 */
internal fun addressText(address: String, localFile: String? = null): AddressText {
  if (localFile != null) {
    // A name can hold marks that turn the text around it: it is drawn without them.
    val path = localFile.map { if (it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt()) '�' else it }.joinToString("")
    val name = path.substringAfterLast('/')
    return AddressText(path.dropLast(name.length), name, "")
  }
  val uri = browserUrl(address)?.let(::URI) ?: return AddressText("", address, "")
  val site = uri.rawAuthority
  val short = if (site.startsWith("www.", ignoreCase = true)) site.drop(4) else site
  val rest = buildString {
    append(uri.rawPath.orEmpty())
    uri.rawQuery?.let { append('?').append(it) }
    uri.rawFragment?.let { append('#').append(it) }
  }
  return AddressText("", if ('.' in short.substringBefore(':')) short else site, if (rest == "/") "" else rest)
}

/** [text] cut to [room] with "…": first the end of [AddressText.after] or of [AddressText.before], then the start of [AddressText.strong]. */
internal fun fitAddress(text: AddressText, room: Int, width: (String) -> Int): AddressText {
  val left = room - width(text.strong)
  if (left < 0) return AddressText("", longest(text.strong.length, room, width) { cutStart(text.strong, it) }, "")
  if (width(text.before) + width(text.after) <= left) return text
  if (text.before.isNotEmpty()) return AddressText(longest(text.before.length, left, width) { cutEnd(text.before, it) }, text.strong, "")
  return AddressText("", text.strong, longest(text.after.length, left, width) { cutEnd(text.after, it) })
}

private fun cutEnd(text: String, keep: Int): String =
  text.take(keep).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it } + CUT

private fun cutStart(text: String, keep: Int): String =
  CUT + text.takeLast(keep).let { if (it.firstOrNull()?.isLowSurrogate() == true) it.drop(1) else it }

/** The longest [cut] that fits in [room], with fewer than [size] characters; empty when not even its mark does. */
private fun longest(size: Int, room: Int, width: (String) -> Int, cut: (Int) -> String): String {
  if (size == 0 || width(CUT) > room) return ""
  var fits = 0
  var over = size
  while (over - fits > 1) {
    val middle = (fits + over) / 2
    if (width(cut(middle)) <= room) fits = middle else over = middle
  }
  return cut(fits)
}

/** What the bar can do without, besides the address, the mark of the page and the three dots. */
internal enum class BarPart { BACK, FORWARD, RELOAD, OPEN, TOOLS, THREAD_NAME, MARK_WORDS }

/** What a bar of [width] has room for, in px at 100 %. The rest is in the menu. */
internal fun barParts(width: Int): Set<BarPart> = BarPart.entries.filterTo(HashSet()) {
  width >= when (it) {
    BarPart.THREAD_NAME -> 560
    BarPart.OPEN, BarPart.TOOLS -> 440
    BarPart.BACK, BarPart.FORWARD, BarPart.MARK_WORDS -> 340
    BarPart.RELOAD -> 300
  }
}
