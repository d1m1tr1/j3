package j3.settings

import j3.agents.AdapterState
import j3.agents.NodeHere
import j3.agents.NodeTrouble
import j3.agents.RowTone
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The line of the adapter in a row of Settings › Agents, in the words of board `2026-12-25-adapters` (#111). */
class AdapterLineTest {
  @Test
  fun `each state has the board's words, its colour and its link`() {
    fun said(state: AdapterState) = adapterLine("0.119.2", state).let { Triple(it.before + it.words, it.tone, it.link) }
    val table = listOf(
      AdapterState.Ready() to Triple("Adapter 0.119.2 · ready", RowTone.DIM, null),
      AdapterState.PartOfJ3() to Triple("Adapter 0.119.2 · part of j3", RowTone.DIM, null),
      AdapterState.Downloading(84_600_000, 226_000_000) to Triple("Adapter 0.119.2 · downloading, 84 of 226 MB", RowTone.DIM, null),
      AdapterState.Downloading(230_000_000, 226_000_000) to Triple("Adapter 0.119.2 · downloading, 226 of 226 MB", RowTone.DIM, null),
      AdapterState.Downloading(0, null) to Triple("Adapter 0.119.2 · downloading…", RowTone.DIM, null),
      AdapterState.Failed("no network") to Triple("Adapter 0.119.2 · the download failed", RowTone.BAD, AdapterLink.TRY_AGAIN),
      AdapterState.NeedsNode(NodeHere.Missing, 20) to Triple("Adapter 0.119.2 · needs Node.js, and there is none for this system", RowTone.ATTENTION, AdapterLink.GET_NODE),
      AdapterState.NeedsNode(NodeHere.TooOld(18), 20) to Triple("Adapter 0.119.2 · needs Node.js 20 or newer, and 18 was found", RowTone.ATTENTION, AdapterLink.GET_NODE),
      AdapterState.NeedsNode(NodeHere.Good("/node"), 22) to Triple("Adapter 0.119.2 · needs npm, which was not found", RowTone.ATTENTION, AdapterLink.GET_NODE),
      AdapterState.Ready(NodeHere.Good("/node", "26.8.2")) to Triple("Adapter 0.119.2 · ready · runs on this computer's Node.js 26.8.2", RowTone.DIM, null),
      AdapterState.PartOfJ3(NodeHere.Good("/node", "24.24.0", own = true)) to Triple("Adapter 0.119.2 · part of j3 · runs on j3's own Node.js 24.24.0", RowTone.DIM, null),
      AdapterState.GettingNode(12_300_000, 53_000_000, first = true) to Triple("Adapter 0.119.2 · downloading Node.js first, 12 of 53 MB", RowTone.DIM, null),
      AdapterState.GettingNode(12_300_000, 53_000_000, first = false) to Triple("Adapter 0.119.2 · downloading Node.js, 12 of 53 MB", RowTone.DIM, null),
      AdapterState.GettingNode(0, null, first = true) to Triple("Adapter 0.119.2 · downloading Node.js first…", RowTone.DIM, null),
      AdapterState.GettingNode(0, null, first = false) to Triple("Adapter 0.119.2 · downloading Node.js…", RowTone.DIM, null),
      AdapterState.NodeFailed("x", NodeTrouble.DOWNLOAD) to Triple("Adapter 0.119.2 · Node.js could not be downloaded", RowTone.BAD, AdapterLink.TRY_AGAIN),
      AdapterState.NodeFailed("x", NodeTrouble.CHECK) to Triple("Adapter 0.119.2 · the downloaded Node.js failed its check", RowTone.BAD, AdapterLink.TRY_AGAIN),
      AdapterState.NodeLater to Triple("Adapter 0.119.2 · Node.js comes with your first message", RowTone.DIM, AdapterLink.DOWNLOAD),
      AdapterState.Later to Triple("Adapter 0.119.2 · comes with your first message", RowTone.DIM, AdapterLink.DOWNLOAD),
    )
    for ((state, wanted) in table) assertEquals(wanted, said(state), "$state")
    assertEquals(listOf("Try again", "Download now", "Get Node.js"), AdapterLink.entries.map { it.label })
    assertEquals("no network" to null, adapterLine("1", AdapterState.Failed("no network")).tip to adapterLine("1", AdapterState.Later).tip)
  }

  @Test
  fun `the switch says what is fetched, from where, and what it does when it is off`() {
    assertEquals("Download adapters in the background", ADAPTER_SETTING)
    assertEquals(
      "Claude Code and Codex each need an adapter, a small program between them and j3, and Node.js to run it. When this computer has no Node.js that is new enough, j3 downloads its own from nodejs.org. Only the adapters use it. The adapter of Claude Code comes from registry.npmjs.org or github.com. When this is off, they come with your first message.",
      settingsPageWord("adapters.note"),
    )
  }
}
