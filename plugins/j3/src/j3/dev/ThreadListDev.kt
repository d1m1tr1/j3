package j3.dev

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intellij.ide.ui.LafManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import j3.J3Paths
import j3.pulls.PullRef
import j3.pulls.PullState
import j3.review.ReviewOf
import j3.threads.J3Thread
import j3.threads.StartedBy
import j3.threads.SubagentInfo
import j3.threads.SubagentState
import j3.threads.ThreadState
import j3.threads.TurnOutcome
import j3.ui.LocalShown
import j3.ui.NEEDS_YOU_ID
import j3.ui.Shown
import j3.ui.ThreadNow
import j3.ui.ThreadsPanelState
import j3.ui.Waiting
import j3.ui.details.NeedsYou
import j3.ui.hoverButtons
import j3.ui.kit.IconButton
import j3.ui.kit.IconButtonSize
import j3.ui.kit.Kit
import j3.ui.kit.KitSpace
import j3.ui.kit.KitThreadChild
import j3.ui.kit.KitThreadRow
import j3.ui.kit.ProvideKit
import j3.ui.kit.SectionTone
import j3.ui.threadsPanelState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import javax.imageio.ImageIO

/**
 * The threads of board A on the kit (Kit.png frame 3, and the rows of `docs/design/2026-12-16-thread-list-a` that the
 * kit can draw so far), as fixed records at a fixed [NOW_MS]. No store and no thread: `thread-list-a` builds the list
 * from them with [threadsPanelState] as the app does.
 */
object ThreadListSamples {
  const val NOW_MS: Long = 1_800_000_000_000L
  private const val MINUTE = 60_000L
  private const val HOUR = 60 * MINUTE
  private const val DAY = 24 * HOUR

  private fun thread(
    id: String, agent: String, title: String, project: String, state: ThreadState = ThreadState.IDLE, finishedAgo: Long? = null, read: Boolean = true,
    outcome: TurnOutcome? = TurnOutcome.DONE,
  ) = J3Thread(
    id, title, "/work/$project", agent, null, state, "session-$id", 0, 0,
    finishedAt = finishedAgo?.let { NOW_MS - it }, outcome = finishedAgo?.let { outcome }, readAt = if (read) NOW_MS else 0,
  )

  /** Frame 3's ten threads, in the order the store would list them. */
  val frame3: List<J3Thread> = listOf(
    thread("imp", "antigravity", "Improvements", "PaperSpace", finishedAgo = 3 * DAY).copy(pinned = true),
    thread("pay", "codex", "Move checkout to the new payments API", "shop", ThreadState.WAITING).copy(turnStartedAt = NOW_MS - 5 * MINUTE, branch = "x/payments-v3"),
    thread("lay", "claude", "Pick a layout for the reader", "PaperSpace", ThreadState.WAITING).copy(turnStartedAt = NOW_MS - 6 * MINUTE, question = true),
    thread("flk", "antigravity", "Fix the flaky terminal test", "j3", finishedAgo = 20 * MINUTE, outcome = TurnOutcome.FAILED).copy(problem = "3 tests fail in TerminalTabsTest"),
    thread("de", "claude", "Translate the guide to German", "PaperSpace", finishedAgo = 30 * MINUTE, outcome = TurnOutcome.LIMITED)
      .copy(limitedUntil = (NOW_MS + HOUR + 12 * MINUTE) / 1000),
    thread("rel", "claude", "Release 0.2.0", "j3", ThreadState.WORKING)
      .copy(turnStartedAt = NOW_MS - 13 * HOUR - 21 * MINUTE, label = "Blue", branch = "j3/release-0.2.0", worktreePath = "/work/.worktrees/release"),
    // Its card is frame 3's `tipcard`: the agent and model, the branch in its own worktree, a check and a talk.
    thread("img", "claude", "Audit image sizes on product pages", "shop", ThreadState.WORKING).copy(
      turnStartedAt = NOW_MS - 4 * MINUTE, modelId = "Opus 5.5", branch = "c/audit-images", worktreePath = "/work/.worktrees/audit-images",
      checkedBy = listOf("Codex"), talked = listOf(j3.threads.Talked("tax", "Cart totals with tax")),
      subagents = listOf(SubagentInfo("k1", "Read the product templates", startedAt = NOW_MS - 3 * MINUTE), SubagentInfo("k2", "Measure image weights", startedAt = NOW_MS - MINUTE)),
    ),
    thread("upd", "codex", "Update button in Settings › Agents", "j3", finishedAgo = 12 * MINUTE, read = false)
      .copy(lastSaid = "Added the button and 6 tests", linesAdded = 48, linesRemoved = 6),
    thread("rev", "claude", "Review: Update button in Settings › Agents", "j3", finishedAgo = 9 * MINUTE)
      .copy(reviewOf = ReviewOf("upd", "Update button in Settings › Agents", "")),
    thread("tax", "claude", "Cart totals with tax", "shop", finishedAgo = 2 * DAY).copy(pull = PullRef(41, PullState.MERGED, false, "https://example.invalid/41", NOW_MS)),
  )

  /** What the two waiting threads of frame 3 ask, as the controller reads it from their transcripts. */
  val frame3Waiting: Map<String, Waiting> = mapOf(
    "pay" to Waiting(
      "Approval", "npm install", since = NOW_MS - 2 * MINUTE, kind = "execute",
      answer = NeedsYou("t1-c1", "Run", "npm install @pay/sdk@3.2.0", "", "2m", allowId = "allow", denyId = "deny", revision = 1),
    ),
    "lay" to Waiting("Question", "two columns, or one with notes inline?", since = NOW_MS - 5 * MINUTE),
  )

  /** What the working threads of frame 3 do. */
  val frame3Doing: Map<String, ThreadNow> = mapOf("rel" to ThreadNow.Running("./gradlew :plugins:j3:test --tests 'j3.ui.*' --continue", NOW_MS - MINUTE))

  /** The list of frame 3, with Release 0.2.0 in front. */
  fun frame3State(): ThreadsPanelState = threadsPanelState(frame3, NOW_MS, selectedId = "rel", waiting = frame3Waiting, doing = frame3Doing)

  /** The rows of ThreadListA.png frames 4 and 5 that the kit can draw so far. */
  val more: List<J3Thread> = listOf(
    thread("draft", "replay", "Try the reader layout", "PaperSpace").copy(sessionId = null, outcome = null),
    thread("plan", "claude", "Plan the export to EPUB", "PaperSpace", ThreadState.WAITING).copy(turnStartedAt = NOW_MS - 3 * MINUTE),
    thread("pinw", "codex", "Keep the cache warm", "shop", ThreadState.WORKING).copy(turnStartedAt = NOW_MS - 7 * MINUTE, pinned = true),
    thread("chk", "claude", "Port the settings page", "j3", ThreadState.WORKING).copy(turnStartedAt = NOW_MS - 9 * MINUTE),
    thread("res", "codex", "Rebuild the search index", "shop", ThreadState.WORKING).copy(turnStartedAt = NOW_MS - 2 * MINUTE),
    thread("kids", "claude", "Split the reader into parts", "PaperSpace", ThreadState.WORKING).copy(
      turnStartedAt = NOW_MS - 6 * MINUTE,
      subagents = listOf(
        SubagentInfo("a1", "Ask before deleting the old files", state = SubagentState.WAITING, startedAt = NOW_MS - 2 * MINUTE),
        SubagentInfo("a2", "Run the reader tests", state = SubagentState.FAILED, startedAt = NOW_MS - 3 * MINUTE, endedAt = NOW_MS - 2 * MINUTE),
      ),
    ),
    thread("scr", "replay", "Sketch a parser", "scratch-1", finishedAgo = 40 * MINUTE, read = false).copy(lastSaid = "Wrote a first parser"),
    thread("old", "codex", "Move the docs to the new site", "j3", ThreadState.SETTLED, finishedAgo = 5 * DAY),
    thread("open", "codex", "Add tax to the cart", "shop", finishedAgo = 3 * HOUR).copy(pull = PullRef(52, PullState.OPEN, false, "https://example.invalid/52", NOW_MS)),
    thread("shut", "claude", "Try a second cart", "shop", finishedAgo = 5 * HOUR).copy(pull = PullRef(50, PullState.CLOSED, false, "https://example.invalid/50", NOW_MS)),
    thread("drf", "claude", "Refund flow", "shop", finishedAgo = 6 * HOUR).copy(pull = PullRef(53, PullState.OPEN, true, "https://example.invalid/53", NOW_MS)),
    thread("sub", "antigravity", "Check the release notes", "j3", finishedAgo = 30 * MINUTE, read = false).copy(startedBy = StartedBy("rel", "Release 0.2.0")),
    thread("gone", "claude", "Fix the docs links", "j3", finishedAgo = 50 * MINUTE, read = false).copy(startedBy = StartedBy("nothere", "Old planning thread")),
  )

  private val moreWaiting: Map<String, Waiting> = mapOf("plan" to Waiting("Plan", "plan ready for review", since = NOW_MS - 3 * MINUTE))
  private val moreDoing: Map<String, ThreadNow> = mapOf(
    "chk" to ThreadNow.ForCheck("Codex", NOW_MS - MINUTE),
    "res" to ThreadNow.ForResource("the dev database", "Rebuild the cache", 90_000L),
  )

  /** The list of the other rows: drafts, a plan, a pinned working row, waits, no project, pull requests, starters, Settled. */
  fun moreState(): ThreadsPanelState =
    threadsPanelState(more + frame3.filter { it.id == "rel" }, NOW_MS, waiting = moreWaiting, doing = moreDoing, scratchIds = setOf("scr"))

  /**
   * Frame 3 with the approval of `pay` in front (ThreadListA.png A6): a command shown whole; with [long] one that does
   * not fit; with [unreadable] a transcript that could not be read.
   */
  fun answerState(long: Boolean = false, unreadable: Boolean = false): ThreadsPanelState {
    val command = if (long) "npm install @pay/sdk@3.2.0 @pay/react@3.2.0 @pay/node@3.2.0 && npm run migrate -- --all" else "npm install @pay/sdk@3.2.0"
    val ask = NeedsYou("t1-c1", "Run", command, "", "2m", allowId = "allow", denyId = "deny", revision = 1).takeIf { !unreadable }
    val waiting = frame3Waiting + ("pay" to Waiting("Approval", command, since = NOW_MS - 2 * MINUTE, kind = "execute", answer = ask, unreadable = unreadable))
    return threadsPanelState(frame3.filter { it.id == "pay" || it.id == "lay" }, NOW_MS, selectedId = "pay", waiting = waiting, doing = frame3Doing)
  }

  /** Frame 3's threads and a scratch thread grouped by project (ThreadListA.png A3 "Group by project"). */
  fun byProjectState(): ThreadsPanelState = threadsPanelState(
    frame3.filter { it.id in setOf("rel", "upd", "rev", "tax") } + more.filter { it.id == "scr" }, NOW_MS, waiting = frame3Waiting, doing = frame3Doing,
    byProject = true, scratchIds = setOf("scr"),
  )

  /** Done rows whose pull requests have long numbers: the chip beside the title and the time at 220 wide (frame 1). */
  fun chipState(): ThreadsPanelState = threadsPanelState(
    listOf(
      thread("c1", "claude", "Cart totals with tax", "shop", finishedAgo = 2 * DAY).copy(pull = PullRef(12873, PullState.MERGED, false, "https://example.invalid/12873", NOW_MS)),
      thread("c2", "codex", "Add tax to the cart", "shop", finishedAgo = 3 * HOUR, read = false)
        .copy(lastSaid = "Opened the pull request", pull = PullRef(10452, PullState.OPEN, false, "https://example.invalid/10452", NOW_MS)),
    ),
    NOW_MS,
  )

  /** A search of frame 3 for `tax` that also found a message of Release 0.2.0 (frame A3). */
  fun foundState(): ThreadsPanelState = frame3State().search(
    "tax", listOf(j3.palette.PaletteItem.MessageItem("rel", "t2-a", "…the tax rules change in the release notes…", "Release 0.2.0")),
  )
}

/** The buttons of [row] as the list draws them ([j3.ui.ThreadRowButtons]). The one at [pointed] is under the pointer. */
@Composable
private fun DevButtons(row: j3.ui.ThreadRow, onHover: Boolean, pointed: Int = -1) {
  for ((at, button) in hoverButtons(row).withIndex()) {
    val (icon, tip) = j3.ui.rowButtonLook(button, row.startedBy?.title)
    // Only the button the pointer is on is drawn hovered, as the board draws it.
    CompositionLocalProvider(LocalShown provides if (at == pointed) Shown(hovered = true) else null) {
      IconButton(icon, tip, onClick = {}, size = IconButtonSize.Row, onSelection = row.selected, onHoverGround = onHover)
    }
  }
}

/** A list of [state] as the kit draws its rows, [width] wide: heads, rows and subagent rows. Until Task 11 it is not the panel. */
@Composable
internal fun DevList(state: ThreadsPanelState, width: Int) {
  Column(
    Modifier.width(width.dp).background(Kit.colors.surfaceIsland).padding(horizontal = KitSpace.dp.s2, vertical = KitSpace.dp.s2),
    verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s0_5),
  ) {
    for (group in state.groups) {
      if (group.headed) j3.ui.kit.SectionLabel(group.title, tone = if (group.id == NEEDS_YOU_ID) SectionTone.Warning else SectionTone.Quiet, count = group.count.takeIf { group.id != j3.ui.PINNED_ID })
      for (row in group.rows) {
        KitThreadRow(row, buttons = { DevButtons(row, onHover = false) })
        for (child in row.children) KitThreadChild(child, onOpen = {})
      }
    }
  }
}

/** The thread list itself ([j3.ui.ThreadsPanel]) on an island, [width] by [height]. */
@Composable
private fun DevPanel(
  state: ThreadsPanelState, width: Int, height: Int, bar: j3.ui.SettleBar? = null, clone: j3.projects.CloneNotice? = null, archived: j3.ui.ArchivedList? = null,
) {
  androidx.compose.foundation.layout.Box(
    Modifier.width(width.dp).height(height.dp).background(Kit.colors.surfaceIsland, androidx.compose.foundation.shape.RoundedCornerShape(j3.ui.kit.KitRadius.dp.panel)),
  ) { j3.ui.ThreadsPanel(state, bar = bar, clone = clone, archived = archived) }
}

/** One row drawn as under the pointer, with its buttons. */
@Composable
private fun DevHovered(state: ThreadsPanelState, id: String, width: Int, pointed: Int) {
  val row = state.groups.flatMap { it.rows }.first { it.threadId == id }
  Column(Modifier.width(width.dp).background(Kit.colors.surfaceIsland).padding(KitSpace.dp.s2)) {
    CompositionLocalProvider(LocalShown provides Shown(hovered = true)) {
      KitThreadRow(row, buttons = { DevButtons(row, onHover = true, pointed = pointed) })
    }
  }
}

/** One row drawn with the keyboard's focus ring on it. */
@Composable
private fun DevFocused(state: ThreadsPanelState, id: String, width: Int) {
  val row = state.groups.flatMap { it.rows }.first { it.threadId == id }
  Column(Modifier.width(width.dp).background(Kit.colors.surfaceIsland).padding(KitSpace.dp.s2)) {
    CompositionLocalProvider(LocalShown provides Shown(focused = true)) { KitThreadRow(row, buttons = { DevButtons(row, onHover = false) }) }
  }
}

/**
 * A row under the pointer with its card under it, as the list shows it after the tooltip's delay (Kit.png frame 3
 * "Tooltip · a popover card"): [j3.ui.kit.CARD_IN] in, [j3.ui.kit.CARD_END] before the row's right, `s1` under it.
 */
@Composable
private fun DevCard(state: ThreadsPanelState, id: String, width: Int) {
  val row = state.groups.flatMap { it.rows }.first { it.threadId == id }
  Column(Modifier.width(width.dp).background(Kit.colors.surfaceIsland).padding(KitSpace.dp.s2)) {
    CompositionLocalProvider(LocalShown provides Shown(hovered = true)) {
      KitThreadRow(row, buttons = { DevButtons(row, onHover = true) })
    }
    j3.ui.kit.KitThreadCard(
      j3.ui.tipLines(row),
      Modifier.padding(start = j3.ui.kit.CARD_IN.dp, end = j3.ui.kit.CARD_END.dp, top = KitSpace.dp.s1).fillMaxWidth(),
    )
  }
}

/** Frame 3 of Kit.png as far as the kit draws it now: the list, the done row and the live row under the pointer. */
@Composable
private fun Frame3Page(theme: String) {
  val state = ThreadListSamples.frame3State()
  Column(Modifier.background(Kit.colors.surfaceFrame).padding(KitSpace.dp.s4), verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s4)) {
    BasicText("thread-list-a · $theme · base ${Kit.px.body.size}", style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
    Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s4)) {
      DevPanel(state, LIST_W, FRAME3_H)
      Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s4)) {
        BasicText("Hover on a done row", style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
        DevHovered(state, "upd", LIST_W, pointed = 2)
        BasicText("Hover on a live row", style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
        DevHovered(state, "flk", LIST_W, pointed = 1)
        BasicText("Tooltip · a popover card", style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
        DevCard(state, "img", LIST_W)
      }
    }
  }
}

/** The other rows (ThreadListA.png frames 4 and 5), and frame 3's list at the narrow widths of frame 1. */
@Composable
private fun MorePage(theme: String) {
  Column(Modifier.background(Kit.colors.surfaceFrame).padding(KitSpace.dp.s4), verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s4)) {
    BasicText("thread-list-a more · $theme", style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
    Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s4)) {
      DevList(ThreadListSamples.moreState(), LIST_W)
      DevList(ThreadListSamples.frame3State(), NARROW_W)
      DevList(ThreadListSamples.frame3State(), NARROWER_W)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s4)) {
      for (width in listOf(LIST_W, CHIP_W)) Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) {
        BasicText("Long pull request numbers, $width wide", style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
        DevList(ThreadListSamples.chipState(), width)
      }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s4)) {
      Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) {
        BasicText("A search: In messages", style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
        DevList(ThreadListSamples.foundState(), LIST_W)
        BasicText("Group by project", style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
        DevList(ThreadListSamples.byProjectState(), LIST_W)
      }
      Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) {
        val more = ThreadListSamples.moreState()
        BasicText("Started by, under the pointer", style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
        DevHovered(more, "sub", LIST_W, pointed = 2)
        BasicText("Settled, under the pointer", style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
        DevHovered(more, "old", LIST_W, pointed = 0)
        BasicText("The keyboard's ring", style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
        DevFocused(more, "chk", LIST_W)
      }
    }
  }
}

/** ThreadListA.png A2, A6 and A8 as the panel draws them: the archive, answering in the row, and the other pages. */
@Composable
private fun PagesPage(theme: String) {
  val muted = Kit.type.secondary.copy(color = Kit.colors.inkMuted)
  val archive = j3.ui.ArchivedList(
    "Archived · 14",
    listOf(j3.threads.ArchivedRow("a1", "Old onboarding flow", "shop", "3d ago"), j3.threads.ArchivedRow("a2", "Try the second layout", "PaperSpace", "2w ago"),
      j3.threads.ArchivedRow("a3", "Spike: local models", "j3", "1mo ago")),
    scopes = true, all = true, empty = null,
  )
  Column(Modifier.background(Kit.colors.surfaceFrame).padding(KitSpace.dp.s4), verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s4)) {
    BasicText("thread-list-a pages · $theme", style = muted)
    Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s4)) {
      Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) {
        BasicText("A2 Archived list", style = muted)
        DevPanel(ThreadListSamples.frame3State(), LIST_W, ARCHIVE_H, archived = archive)
        BasicText("A2 Archived list, 240 wide", style = muted)
        DevPanel(ThreadListSamples.frame3State(), NARROW_W, ARCHIVE_NARROW_H, archived = archive)
      }
      Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) {
        BasicText("A6 Selected approval, shown whole", style = muted)
        DevPanel(ThreadListSamples.answerState(), LIST_W, ANSWER_H)
        BasicText("A6 Selected, 240 wide: the command does not fit", style = muted)
        DevPanel(ThreadListSamples.answerState(long = true), NARROW_W, ANSWER_H)
        BasicText("A6 Selected, the transcript cannot be read", style = muted)
        DevPanel(ThreadListSamples.answerState(unreadable = true), LIST_W, ANSWER_H)
      }
      Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) {
        BasicText("A8 Empty", style = muted)
        DevPanel(ThreadsPanelState(emptyList(), archivedLink = "Archived · 2"), LIST_W, EMPTY_H)
        BasicText("A8 Filter leaves nothing", style = muted)
        DevPanel(ThreadsPanelState(emptyList(), filtered = true, archivedLink = "Archived · 14"), LIST_W, LINE_H)
        BasicText("A8 Settle bar, removal bar at 240, clone notice", style = muted)
        DevPanel(
          ThreadListSamples.frame3State(), LIST_W, BAR_H,
          bar = j3.ui.SettleBar("img", "Settled “Audit image sizes on product pages” · worktree removed", canUndo = true),
          clone = j3.projects.CloneNotice("shop", "the address asks for a sign-in that git does not have."),
        )
        DevPanel(
          ThreadsPanelState(emptyList(), filtered = true), NARROW_W, REMOVAL_H,
          bar = j3.ui.SettleBar(
            j3.ui.REMOVAL_BAR, "PaperSpace is out of j3 and out of every workspace. Its 4 threads are out of sight, not deleted. The folder, its files, worktrees and branches stay.",
            canUndo = false, act = j3.ui.BarAct.UndoRemoval(j3.projects.RemovedPlaces("/work/PaperSpace", 1, emptyMap()), "PaperSpace"),
          ),
        )
      }
    }
  }
}

/** The widths of the panel: frame 3, and frame 1's narrow ones. */
private const val LIST_W = 316
private const val NARROW_W = 240
private const val NARROWER_W = 200
/** The narrowest panel that keeps a project's mark (frame 1, Call 11). */
private const val CHIP_W = 220
private const val PAGE_W = 2 * LIST_W + 3 * KitSpace.s4
private const val MORE_W = LIST_W + NARROW_W + NARROWER_W + 4 * KitSpace.s4

/** The heights of the panels of the pictures. */
private const val FRAME3_H = 640
private const val ARCHIVE_H = 220
private const val ARCHIVE_NARROW_H = 330
private const val ANSWER_H = 300
private const val EMPTY_H = 300
private const val LINE_H = 160
private const val BAR_H = 480
private const val REMOVAL_H = 220
private const val PAGES_W = 3 * LIST_W + 4 * KitSpace.s4

/**
 * `thread-list-a`: board A's rows drawn by the kit from [ThreadListSamples] in j3 Light and j3 Dark
 * (`dev-list-a-<frame3|more|pages>-<light|dark>.png`), and frame 3 and the other rows at the Appearance sizes 15 and
 * 18 (`dev-list-a-<frame3|more>-<light|dark>-<15|18>.png`). No store, no thread, no agent. The theme is put back.
 */
internal suspend fun threadListA(@Suppress("UNUSED_PARAMETER") project: Project): String {
  val laf = LafManager.getInstance()
  val before = withContext(Dispatchers.EDT) { laf.currentUIThemeLookAndFeel }
  val files = ArrayList<String>()
  // Off the UI thread, and never through a link: a picture is written only into the dev home itself.
  suspend fun write(image: java.awt.image.BufferedImage, name: String) = withContext(Dispatchers.IO) {
    val target = J3Paths.home().resolve(name)
    java.nio.file.Files.newOutputStream(
      target, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING, java.nio.file.StandardOpenOption.WRITE,
      java.nio.file.LinkOption.NOFOLLOW_LINKS,
    ).use { ImageIO.write(image, "png", it) }
    files += "$name ${image.width}x${image.height}"
  }
  try {
    // High Contrast is out for now (the user, 2026-12-16): j3 Light and j3 Dark only.
    for ((theme, name) in listOf(j3.ui.J3_LIGHT to "light", j3.ui.J3_DARK to "dark")) {
      val found = withContext(Dispatchers.EDT) {
        laf.installedThemes.firstOrNull { it.id == theme }?.let { laf.setCurrentLookAndFeel(it, false); laf.updateUI(); true } ?: false
      }
      if (!found) {
        files += "$name: theme $theme not installed"
        continue
      }
      delay(THEME_SETTLE_MS)
      // Drawn on the UI thread, where the theme is; written off it.
      write(withContext(Dispatchers.EDT) { StatesSheet.compose(PAGE_W) { Frame3Page(name) } }, "dev-list-a-frame3-$name.png")
      write(withContext(Dispatchers.EDT) { StatesSheet.compose(MORE_W) { MorePage(name) } }, "dev-list-a-more-$name.png")
      write(withContext(Dispatchers.EDT) { StatesSheet.compose(PAGES_W) { PagesPage(name) } }, "dev-list-a-pages-$name.png")
      for (base in listOf(15, 18)) {
        write(withContext(Dispatchers.EDT) { StatesSheet.compose(PAGE_W) { ProvideKit(base = base) { Frame3Page("$name $base") } } }, "dev-list-a-frame3-$name-$base.png")
        write(withContext(Dispatchers.EDT) { StatesSheet.compose(MORE_W) { ProvideKit(base = base) { MorePage("$name $base") } } }, "dev-list-a-more-$name-$base.png")
      }
    }
  }
  finally {
    withContext(NonCancellable + Dispatchers.EDT) { if (before != null) { laf.setCurrentLookAndFeel(before, false); laf.updateUI() } }
  }
  return files.joinToString("; ")
}

/** How long a new theme is given to reach every part before a picture. */
private const val THEME_SETTLE_MS = 3500L
