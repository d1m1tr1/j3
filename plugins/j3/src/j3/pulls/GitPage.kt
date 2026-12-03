package j3.pulls

/*
 * Settings › Git and pull requests (board `Ship`, 5), the pure part: what the page says of `gh`, and its words.
 */

const val GH_SETTING: String = "Pull requests through gh"
const val DRAFTS_SETTING: String = "Create pull requests as drafts"
const val DRAFTS_NOTE: String = "The sheet's Draft box starts ticked."
/** The switch of git's background fetch. Off until the user turns it on: then nothing fetches by itself ([j3.ui.fetchStrategy]). */
const val FETCH_SETTING: String = "Fetch from remotes in the background"
const val FETCH_NOTE: String = "Every 20 minutes, with your own git sign-in. Off: counts update when you fetch, pull or push."
const val GIT_PAGE_FOOTER: String = "github.com only. Other hosts keep the compare page. j3 never merges or closes a pull request."

private const val NEVER_READS = "j3 uses your own gh with whatever sign-in it has, and never reads it."
private val VERSION = Regex("^gh version (\\d{1,4})\\.(\\d{1,4})(?:\\.\\d{1,6})?\\b")

/**
 * The line under `Pull requests through gh`, from `gh --version` ([found]): `Found gh 2.62. …`; the sentence of a
 * problem otherwise. Of what `gh` printed only a version of digits is said.
 */
fun ghFoundLine(found: GhResult): String = when (found) {
  is GhResult.Done -> VERSION.find(found.output.lineSequence().firstOrNull().orEmpty().trim())?.let { "Found gh ${it.groupValues[1]}.${it.groupValues[2]}. $NEVER_READS" } ?: "Found gh. $NEVER_READS"
  is GhResult.Problem -> ghSentence(found.problem)
}
