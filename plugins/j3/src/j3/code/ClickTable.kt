package j3.code

/*
 * A click table: where a click is made and what it should give. The tests of every language run their tables
 * through [resolve]; the dev command `code-rust` runs the Rust table through the app's own service.
 */

/** The offset of [on] inside the first [at] of [text]: how a click is named in a table. */
internal fun offsetOf(text: String, at: String, on: String): Int {
  val place = text.indexOf(at)
  require(place >= 0) { "no '$at' in the text" }
  val inside = at.indexOf(on)
  require(inside >= 0) { "no '$on' in '$at'" }
  return place + inside
}

/** What a click should give: one place ([E], by the start of its declaring line), a list ([C]), outside ([O]) or nothing ([N]). */
internal sealed interface Want

/** [root] null is the root of the first view. */
internal data class E(val file: String, val head: String, val root: String? = null, val line: Int? = null) : Want
internal data class C(val count: Int, val first: String) : Want
internal data class O(val what: String) : Want
internal data object N : Want

/** A click in [file] on the name [on] inside the first [at] of its text. */
internal data class Click(val file: String, val at: String, val on: String, val want: Want)
