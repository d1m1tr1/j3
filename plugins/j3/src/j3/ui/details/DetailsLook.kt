package j3.ui.details

import j3.ui.Ink
import j3.ui.J3Palette
import j3.ui.QUIET_CONTRAST
import j3.ui.ink

/**
 * Every colour of words in the Details window on the ground it stands on, in the theme that is [dark] or light.
 * The window is drawn with these shades, and the states sheet and a test hold each against its least contrast.
 */
fun detailsInks(dark: Boolean): List<Ink> {
  val p = J3Palette
  fun on(name: String, text: j3.ui.Shade, ground: j3.ui.Shade = p.panel, limit: Double = j3.ui.TEXT_CONTRAST) = ink(name, text, ground, dark, limit)
  return listOf(
    on("words", p.text), on("head of a block", p.dim), on("name of a fact", p.dim), on("summary of a folded block", p.quiet),
    on("folder", p.soft), on("link", p.link), on("foot", p.quiet), on("problem", p.red),
    on("NEEDS YOU", p.needHead, p.needGround), on("age of a request", p.needAge, p.needGround), on("request", p.text, p.needGround),
    on("command of a request", p.text, p.panel), on("Allow once", p.onAccent, p.accent), on("Deny", p.text, p.needGround), on("Show in thread", p.link, p.needGround),
    on("setup files line", p.needText, p.needGround), on("setup files names", p.needAge, p.needGround),
    on("row that runs", p.text, p.rowGround), on("command of a row that runs", p.dim, p.rowGround), on("running", p.live, p.rowGround), on("running, plain row", p.live),
    on("needs you, row", p.amber), on("failed, row", p.red), on("mark of a plugin", p.soft), on("skill chip", p.soft, p.hover),
    on("icon button", p.dim, limit = QUIET_CONTRAST), on("row button", p.soft, limit = QUIET_CONTRAST), on("row button on a row that runs", p.soft, p.rowGround, QUIET_CONTRAST),
    on("button that is off", p.disabledText, limit = QUIET_CONTRAST), on("repository that is not initialised", p.quiet),
  )
}
