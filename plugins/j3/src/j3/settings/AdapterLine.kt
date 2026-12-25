package j3.settings

import j3.agents.AdapterState
import j3.agents.NodeHere
import j3.agents.NodeTrouble
import j3.agents.RowTone
import j3.agents.versionWord

/** What a press on the line of an adapter does. */
enum class AdapterLink(val label: String) {
  TRY_AGAIN(versionWord("adapter.line.again")), DOWNLOAD(versionWord("adapter.line.now")), GET_NODE(versionWord("adapter.line.node")),
}

/** The last line of an agent's row: [before] is dim, [words] have the colour of [tone], and the [link] follows them. [tip]: what they say under the pointer. */
data class AdapterLine(val before: String, val words: String, val tone: RowTone, val link: AdapterLink? = null, val tip: String? = null)

private const val MB = 1_000_000L

/** How the adapter [version] stands, in the words of the boards `2026-12-25-adapters`, A1 and A2 (#111), and `2026-12-25-easy-start-screens`, E1 and E2 (#112). */
internal fun adapterLine(version: String, state: AdapterState): AdapterLine {
  fun line(key: String, vararg args: String, tone: RowTone = RowTone.DIM, link: AdapterLink? = null, tip: String? = null) =
    AdapterLine(versionWord("adapter.line", version), versionWord("adapter.line.$key", *args), tone, link, tip)
  fun runs(line: AdapterLine, on: NodeHere.Good?) = if (on == null) line else line.copy(words = line.words + versionWord(if (on.own) "adapter.line.runsOwn" else "adapter.line.runsHere", on.version))
  return when (state) {
    is AdapterState.Ready -> runs(line("ready"), state.on)
    is AdapterState.PartOfJ3 -> runs(line("part"), state.on)
    is AdapterState.GettingNode -> {
      val key = if (state.first) "nodeFirst" else "node"
      if (state.of == null) line("${key}Comes") else line("${key}Bytes", "${minOf(state.done, state.of) / MB}", "${state.of / MB}")
    }
    is AdapterState.NodeFailed ->
      line(if (state.trouble == NodeTrouble.CHECK) "nodeCheck" else "nodeFailed", tone = RowTone.BAD, link = AdapterLink.TRY_AGAIN, tip = state.why.takeIf { it.isNotBlank() })
    AdapterState.NodeLater -> line("nodeLater", link = AdapterLink.DOWNLOAD)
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
