package j3.settings

import j3.agents.AdapterState
import j3.agents.NodeHere
import j3.agents.RowTone
import j3.agents.versionWord

/** What a press on the line of an adapter does. */
enum class AdapterLink(val label: String) {
  TRY_AGAIN(versionWord("adapter.line.again")), DOWNLOAD(versionWord("adapter.line.now")), GET_NODE(versionWord("adapter.line.node")),
}

/** The last line of an agent's row: [before] is dim, [words] have the colour of [tone], and the [link] follows them. [tip]: what they say under the pointer. */
data class AdapterLine(val before: String, val words: String, val tone: RowTone, val link: AdapterLink? = null, val tip: String? = null)

private const val MB = 1_000_000L

/** How the adapter [version] stands, in the words of board `2026-12-25-adapters`, frames A1 and A2 (#111). */
internal fun adapterLine(version: String, state: AdapterState): AdapterLine {
  fun line(key: String, vararg args: String, tone: RowTone = RowTone.DIM, link: AdapterLink? = null, tip: String? = null) =
    AdapterLine(versionWord("adapter.line", version), versionWord("adapter.line.$key", *args), tone, link, tip)
  return when (state) {
    AdapterState.Ready -> line("ready")
    AdapterState.PartOfJ3 -> line("part")
    AdapterState.Later -> line("later", link = AdapterLink.DOWNLOAD)
    is AdapterState.Downloading ->
      if (state.of == null) line("downloading") else line("bytes", "${minOf(state.done, state.of) / MB}", "${state.of / MB}")
    is AdapterState.Failed -> line("failed", tone = RowTone.BAD, link = AdapterLink.TRY_AGAIN, tip = state.why.takeIf { it.isNotBlank() })
    is AdapterState.NeedsNode -> when (state.node) {
      NodeHere.Missing -> line("noNode", tone = RowTone.ATTENTION, link = AdapterLink.GET_NODE)
      is NodeHere.TooOld -> line("oldNode", "${state.minimum}", "${state.node.major}", tone = RowTone.ATTENTION, link = AdapterLink.GET_NODE)
      // It comes with Node.js.
      is NodeHere.Good -> line("noNpm", tone = RowTone.ATTENTION, link = AdapterLink.GET_NODE)
    }
  }
}
