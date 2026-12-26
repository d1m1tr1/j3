package j3.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.sessions.QueueHold
import j3.setup.SetupGroup
import j3.setup.SetupGroupView
import j3.setup.SetupRow
import j3.threads.BackgroundKind
import j3.threads.BackgroundState
import j3.threads.ThreadWork
import j3.threads.WorkBackground
import j3.threads.WorkCheck
import j3.threads.WorkFiles
import j3.threads.WorkMessage
import j3.threads.WorkRead
import j3.threads.WorkReview
import j3.threads.WorkReviewer
import j3.threads.WorkStep
import j3.threads.WorkTask
import j3.threads.WorkTasks
import j3.threads.WorkThread
import j3.ui.kit.DotState
import j3.ui.kit.Kit
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** Plan 2.2 & 2.3: verifies and captures the joined Details panel across J1–J4 in Light, Dark, and High Contrast (320px & 240px). */
@OptIn(ExperimentalTestApi::class)
class DetailsJoinedUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  private val nowMs = 1_000_000L
  private val commands = listOf(
    CommandRow("Test", "./bazel.cmd test //plugins/j3:j3-tests_test", null),
    CommandRow("Build", "./bazel.cmd build //plugins/j3:j3", null),
  )
  private val workspace = Workspace(
    rows = listOf(
      FactRow("Project", "j3", dot = 1),
      FactRow("Place", "This checkout"),
      FactRow("Branch", "j3/fixes-0.1.9"),
      FactRow("Folder", "~/XcodeProjects/j3-nav", style = FactStyle.PATH, tip = "/Users/d1m1tr1/XcodeProjects/j3-nav"),
    ),
    folder = "/Users/d1m1tr1/XcodeProjects/j3-nav",
    commands = commands,
    checkoutBranch = "j3/fixes-0.1.9",
  )
  private val changedFiles = listOf(
    ChangedFileRow("plugins/j3/src/j3/ui/details/DetailsJoinedView.kt", 120, 4),
    ChangedFileRow("plugins/j3/src/j3/ui/details/ThreadWorkModel.kt", 48, 12),
    ChangedFileRow("plugins/j3/src/j3/ui/RowMenu.kt", 8, 2),
  )
  private val notes = NotesRow(
    "2 decisions · 4 open",
    "2 decisions · 4 open · kept by the agent",
    kept = true,
    openItems = listOf("Check narrow 240px", "Capture High Contrast"),
    decisionItems = listOf("Use quiet cards instead of divider lines"),
  )
  private val usage = UsageFacts(42, "84k", "of 200k", emptyList(), command = "usage", summary = "84k of 200k", grid = listOf(FactRow("This turn", "18k"), FactRow("Thread", "4 turns")))
  private val setup = Setup(
    agent = "Claude Code",
    groups = listOf(SetupGroupView(SetupGroup.SKILLS, "Skills", 12, listOf(SetupRow("tdd", source = "User")), collapsed = true)),
    used = setOf("tdd"),
    missing = emptyList(),
    summary = "3 instructions · 12 skills",
  )
  private val snaps = Snapshots(listOf(SnapRow(3, "Turn 3", "before “add the test”", "6m"), SnapRow(1, "Start", "the folder before the first message", "14m")), 0, null, null)
  private val threadInfo = listOf(
    FactRow("Agent", "Claude Code", "· 1.0.48"),
    FactRow("Model", "Opus 4.1"),
    FactRow("Mode", "Full access"),
    FactRow("Started", "today 14:12"),
    FactRow("Turns", "4"),
  )

  private fun liveItem(
    key: String,
    kind: j3.sessions.LiveKind,
    label: String,
    command: String,
    startedAt: Long,
    state: j3.sessions.LiveState = j3.sessions.LiveState.RUNNING,
    endedAt: Long? = null,
    exit: Int? = null,
  ): LiveItem {
    val owner = j3.sessions.Owner(1L, "s1")
    val entry = j3.sessions.LiveEntry(
      key = key,
      taskId = key,
      kind = kind,
      provider = j3.sessions.LiveProvider.CLAUDE,
      owner = owner,
      label = label,
      command = command,
      startedAt = startedAt,
      state = state,
      endedAt = endedAt,
      exit = exit,
      toolKey = key,
    )
    val running = state == j3.sessions.LiveState.RUNNING
    val work = j3.sessions.LiveWorkState(
      entries = listOf(entry),
      openTurn = if (running) 1L else null,
      reply = j3.sessions.Reply(1L, startedAt - 1_000L, endedAt = if (running) null else endedAt),
    )
    return liveGroups(
      work,
      turnRuns = running,
      queued = false,
      agentAlive = true,
      openedOnto = false,
      now = nowMs,
      askedOwner = owner,
    ).let { (it.background.orEmpty() + it.ended.orEmpty()).first() }
  }

  private fun baseWorking(
    id: String,
    agent: String,
    step: WorkStep,
    tasks: WorkTasks? = WorkTasks(
      now = listOf(
        WorkTask("Write failing test", done = true, running = false),
        WorkTask("Update Details panel", done = true, running = false),
        WorkTask("Verify narrow 240px", done = false, running = true, since = nowMs - 32_000L),
        WorkTask("Run full suite", done = false, running = false),
      ),
      leftOpen = listOf(WorkTask("Re-check Linux timings", done = false, running = false)),
    ),
    bg: List<WorkBackground> = listOf(
      WorkBackground("sub-1", BackgroundKind.SUBAGENT, "Code Reviewer", null, nowMs - 45_000L, BackgroundState.RUNNING),
      WorkBackground("cmd-1", BackgroundKind.COMMAND, "./bazel.cmd test //plugins/j3:j3-tests_test", "./bazel.cmd test //plugins/j3:j3-tests_test", nowMs - 110_000L, BackgroundState.RUNNING),
    ),
    waiting: List<WorkMessage> = listOf(
      WorkMessage("q1", from = null, fromAgent = null, firstLine = "Check narrow 240px layout too", since = nowMs - 18_000L, read = WorkRead.AFTER_STEP),
    ),
    ended: List<WorkBackground> = listOf(
      WorkBackground("end-1", BackgroundKind.SUBAGENT, "Spec Reviewer", null, nowMs - 240_000L, BackgroundState.FINISHED, endedAt = nowMs - 120_000L),
      WorkBackground("end-2", BackgroundKind.COMMAND, "git status -s", "git status -s", nowMs - 180_000L, BackgroundState.FAILED, exitCode = 1, endedAt = nowMs - 90_000L),
    ),
    check: WorkCheck? = WorkCheck("Test", passed = true, exitCode = 0, at = nowMs - 180_000L),
    files: WorkFiles? = WorkFiles(3, 176, 18),
    reviewer: WorkReviewer? = WorkReviewer(WorkReview.CHOSEN, "codex"),
    waitingBg: Set<String> = emptySet(),
    autoTurns: Int = 0,
    withLive: Boolean = true,
  ): DetailsFacts {
    val liveGroups = if (!withLive || (bg.isEmpty() && ended.isEmpty())) null else LiveGroups(
      reply = false,
      background = bg.takeIf { it.isNotEmpty() }?.map {
        liveItem(
          it.key,
          if (it.kind == BackgroundKind.COMMAND) j3.sessions.LiveKind.COMMAND else j3.sessions.LiveKind.SUBAGENT,
          it.label,
          it.command ?: it.label,
          it.startedAt ?: nowMs,
        )
      },
      ended = ended.takeIf { it.isNotEmpty() }?.map {
        liveItem(
          it.key,
          if (it.kind == BackgroundKind.COMMAND) j3.sessions.LiveKind.COMMAND else j3.sessions.LiveKind.SUBAGENT,
          it.label,
          it.command ?: it.label,
          it.startedAt ?: nowMs,
          state = if (it.state == BackgroundState.FAILED) j3.sessions.LiveState.FAILED else j3.sessions.LiveState.ENDED,
          endedAt = it.endedAt,
          exit = it.exitCode,
        )
      },
      emptyLine = false,
      header = "Working",
      headerLine = null,
    )
    return DetailsFacts(
      title = "0.1.9: Details",
      threadId = id,
      started = true,
      activity = ActivityHeader("Working", DotState.Working, "Turn 4 · 3m"),
      live = liveGroups,
      workspace = workspace,
      notes = notes,
      usage = usage,
      setup = setup.copy(agent = agent),
      snapshots = snaps,
      thread = threadInfo,
      work = ThreadWork(
        step = step,
        tasks = tasks,
        background = bg,
        waiting = waiting,
        ended = ended,
        checks = check,
        files = files,
        reviewer = reviewer,
        threads = listOf(WorkThread("coord", "working to 0.2.0", sent = 2, received = 3)),
      ),
      changedFiles = if (files != null) changedFiles else emptyList(),
      waitingBackgroundKeys = waitingBg,
      turnsWithoutUser = autoTurns,
    )
  }

  private fun ComposeUiTest.capture(tag: String, name: String) {
    waitForIdle()
    if (System.getenv("J3_DETAILS_SHOTS") != "1") return
    val dir = System.getenv("J3_DETAILS_SHOTS_DIR")?.let { Path.of(it) }
      ?: Path.of(System.getenv("TEST_UNDECLARED_OUTPUTS_DIR") ?: "/tmp/j3-details-joined-shots").resolve("details")
    Files.createDirectories(dir)
    val image = onNodeWithTag(tag).captureToImage()
    val pixels = image.toPixelMap()
    val png = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_ARGB)
    val row = IntArray(image.width)
    for (y in 0 until image.height) {
      for (x in row.indices) row[x] = pixels[x, y].toArgb()
      png.setRGB(0, y, image.width, 1, row, 0, image.height)
    }
    assertTrue(ImageIO.write(png, "png", dir.resolve("$name.png").toFile()))
  }

  @Composable
  private fun BoardFrame(mode: KitMode, tag: String, title: String, content: @Composable () -> Unit) {
    val kit = kitValues(mode)
    JewelTheme(testTheme(kit), swingCompatMode = false) {
      CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
        Column(
          Modifier.testTag(tag).background(Kit.colors.surfaceFrame).padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          BasicText("$title · ${mode.name}", style = Kit.type.bodyStrong.copy(color = Kit.colors.ink))
          content()
        }
      }
    }
  }

  @Composable
  private fun ColumnShot(caption: String, widthDp: Int, heightDp: Int, facts: DetailsFacts, folded: Set<String> = DEFAULT_FOLDED, actions: DetailsActions = DetailsActions()) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      BasicText(caption, style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
      Box(
        Modifier.size(widthDp.dp, heightDp.dp)
          .border(1.dp, Kit.colors.border, RoundedCornerShape(8.dp))
      ) {
        DetailsJoinedPanel(facts, folded, actions, nowMs = nowMs)
      }
    }
  }

  @Test
  fun `J1 four agents at work - light, dark, and high contrast`() {
    val claude = baseWorking("t-claude", "Claude Code", WorkStep("s1", "./bazel.cmd test //plugins/j3:j3-tests_test", command = true, since = nowMs - 14_000L))
    val codex = baseWorking(
      "t-codex", "Codex", WorkStep("s2", "Editing ThreadWorkModel.kt", command = false, since = nowMs - 9_000L),
      bg = listOf(WorkBackground("cmd-2", BackgroundKind.COMMAND, "git diff --stat", null, nowMs - 20_000L, BackgroundState.RUNNING)),
      waiting = emptyList(), ended = emptyList(),
    )
    val agy = baseWorking(
      "t-agy", "Antigravity", WorkStep("s3", "Verifying Details screenshots", command = false, since = nowMs - 22_000L),
      waitingBg = setOf("sub-1"),
      waiting = listOf(
        WorkMessage("q2", from = "working to 0.2.0", fromAgent = "claude", firstLine = "Send report after Part B", since = nowMs - 30_000L, read = WorkRead.AFTER_TURN),
      ),
      autoTurns = 8,
    )
    val added = baseWorking(
      "t-added", "My custom agent", WorkStep("s4", "", command = false, since = nowMs - 5_000L),
      tasks = null, bg = emptyList(), waiting = emptyList(), ended = emptyList(), check = null, files = null, reviewer = WorkReviewer(WorkReview.NONE),
    ).copy(work = ThreadWork(step = WorkStep("s4", "", command = false, since = nowMs - 5_000L), reviewer = WorkReviewer(WorkReview.NONE)))

    val liveActions = DetailsActions(
      live = LiveActions(
        groupFolded = { it != LiveGroup.Background },
        itemOpen = { false },
      ),
    )
    for (mode in listOf(KitMode.Light, KitMode.Dark, KitMode.HighContrast)) {
      runDesktopComposeUiTest(width = 1480, height = 840) {
        setContent {
          BoardFrame(mode, "j1-board", "J1 · Four agents at work (340px)") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
              ColumnShot("Claude Code", 340, 740, claude, actions = liveActions)
              ColumnShot("Codex", 340, 740, codex, actions = liveActions)
              ColumnShot("Antigravity (live waiting subagent + 8th turn)", 340, 740, agy, actions = liveActions)
              ColumnShot("Added agent (minimal)", 340, 740, added, actions = liveActions)
            }
          }
        }
        // A9: waiting indicator appears on the REAL LiveItemRow (live-sub-1), not just the fallback row!
        assertEquals(2, onAllNodesWithTag("live-sub-1").fetchSemanticsNodes().size)
        onNode(androidx.compose.ui.test.hasTestTag("live-sub-1") and androidx.compose.ui.test.hasText("needs you")).assertExists()
        onNodeWithText("8 of 10 turns without you").assertExists()
        onNodeWithText("Writing the answer").assertExists()
        // K3: exact Usage & Agent setup summaries at 340px (Agent name is in Agent card head, setup summary is "12 skills").
        assertTrue(onAllNodesWithText("turn 18k · 84k of 200k").fetchSemanticsNodes().size >= 4)
        assertTrue(onAllNodesWithContentDescription("Agent setup, collapsed, 12 skills").fetchSemanticsNodes().size >= 4)
        capture("j1-board", "joined-j1-${mode.name.lowercase()}")
      }
    }
  }

  @Test
  fun `J2 turn states - waits for you, done, stopped, failed, limit reached`() {
    val ask = NeedsYou("p1", "Run", "./bazel.cmd test //plugins/j3:j3-tests_test --cache_test_results=no", "", "1m", "allow", "deny")
    val waits = baseWorking("t-wait", "Claude Code", WorkStep("s1", "Running", true, null), bg = emptyList(), ended = emptyList()).copy(
      activity = ActivityHeader("Waits for you", DotState.Waiting, "Turn 4 · 3m"),
      needsYou = ask,
      queueHold = QueueHold.AFTER_ANSWER,
      work = ThreadWork(
        waiting = listOf(WorkMessage("q-wait", from = null, fromAgent = null, firstLine = "Please include narrow shots", since = nowMs - 12_000L, read = WorkRead.AFTER_ANSWER)),
        checks = WorkCheck("Test", passed = true, exitCode = 0, at = nowMs - 60_000L),
        files = WorkFiles(3, 176, 18),
        reviewer = WorkReviewer(WorkReview.CHOSEN, "codex"),
      ),
    )
    val done = baseWorking("t-done", "Claude Code", WorkStep("s1", "", false, null), bg = emptyList(), waiting = emptyList(), ended = emptyList()).copy(
      activity = ActivityHeader("Done", DotState.Idle, "Turn 4 · 2m"),
      lastSaid = "All 148 tests passed and both light and dark screenshots look clean.",
      work = ThreadWork(
        tasks = WorkTasks(listOf(WorkTask("Write failing test", true, false), WorkTask("Build feature", true, false)), emptyList()),
        checks = WorkCheck("Test", passed = true, exitCode = 0, at = nowMs - 120_000L),
        files = WorkFiles(3, 176, 18),
        reviewer = WorkReviewer(WorkReview.ENDED, "codex", findings = 3),
      ),
      reviewThreadId = "rev-1",
    )
    val stopped = baseWorking("t-stop", "Codex", WorkStep("s1", "", false, null), bg = emptyList(), ended = emptyList(), files = null).copy(
      activity = ActivityHeader("Stopped", DotState.Idle, "Turn 4 · 1m"),
      queueHold = QueueHold.STOPPED,
      work = ThreadWork(
        waiting = listOf(WorkMessage("q-stop", from = null, fromAgent = null, firstLine = "Continue after fixing compile", since = nowMs - 40_000L, read = WorkRead.HELD)),
        reviewer = WorkReviewer(WorkReview.CHOSEN, "claude"),
      ),
    )
    val failed = baseWorking("t-fail", "Antigravity", WorkStep("s1", "", false, null), bg = emptyList(), waiting = emptyList(), ended = emptyList(), files = null).copy(
      activity = ActivityHeader("Failed", DotState.Failed, "Turn 4 · 48s"),
      failedProblem = "The agent closed before finishing the turn.",
      work = ThreadWork(
        checks = WorkCheck("Build", passed = false, exitCode = 1, at = nowMs - 48_000L),
        reviewer = WorkReviewer(WorkReview.NONE),
      ),
    )
    val limited = baseWorking("t-lim", "Claude Code", WorkStep("s1", "", false, null), bg = emptyList(), waiting = emptyList(), ended = emptyList(), files = null).copy(
      activity = ActivityHeader("Limit reached", DotState.Waiting, "Turn 4"),
      isLimited = true,
      limitNote = "Usage limit reached for Opus.",
      limitResetAt = "16:00",
      work = ThreadWork(reviewer = WorkReviewer(WorkReview.NONE)),
    )

    val j2Actions = DetailsActions(resumeAfterLimit = {}, changeAgent = {})
    for (mode in listOf(KitMode.Light, KitMode.Dark)) {
      runDesktopComposeUiTest(width = 1820, height = 720) {
        setContent {
          BoardFrame(mode, "j2-board", "J2 · Turn states (340px)") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
              ColumnShot("Waits for you", 340, 620, waits, actions = j2Actions)
              ColumnShot("Done", 340, 620, done, actions = j2Actions)
              ColumnShot("Stopped", 340, 620, stopped, actions = j2Actions)
              ColumnShot("Failed", 340, 620, failed, actions = j2Actions)
              ColumnShot("Limit reached", 340, 620, limited, actions = j2Actions)
            }
          }
        }
        // Waits for you: "Show in chat" exists, NO "Approve once", waiting message says "held until you answer" with NO "Send now" on that card.
        onNodeWithText("Show in chat").assertExists()
        onNodeWithText("Approve once").assertDoesNotExist()
        onNodeWithText("held until you answer", substring = true).assertExists()
        // Only the stopped card has "Send now" (1 total across the 5 cards).
        assertEquals(1, onAllNodesWithText("Send now").fetchSemanticsNodes().size)
        onNodeWithText("You stopped it.").assertExists()
        // Coordinator rule: "Try again" stays hidden (j3 has no retry action in 0.1.9).
        onNodeWithText("Try again").assertDoesNotExist()
        onNodeWithText("Go on at 16:00").assertExists()
        onNodeWithText("Build failed").assertExists()
        capture("j2-board", "joined-j2-${mode.name.lowercase()}")
      }
    }
  }

  @Test
  fun `J3 reviewer states and review thread`() {
    fun card(id: String, reviewer: WorkReviewer?, hasFiles: Boolean = true, signIn: Boolean = false, target: ReviewTargetInfo? = null) =
      DetailsFacts(
        title = "0.1.9", threadId = id, started = true,
        activity = ActivityHeader("Done", DotState.Idle, "Turn 2"),
        lastSaid = "Ready for review.",
        work = ThreadWork(
          files = if (hasFiles) WorkFiles(3, 48, 12) else null,
          reviewer = reviewer,
        ),
        changedFiles = if (hasFiles) changedFiles else emptyList(),
        reviewThreadId = "rev-1",
        reviewerSignIn = signIn,
        reviewTarget = target,
      )

    val none = card("r-none", WorkReviewer(WorkReview.NONE))
    val chosen = card("r-chosen", WorkReviewer(WorkReview.CHOSEN, "codex"))
    val noChanges = card("r-nochanges", WorkReviewer(WorkReview.CHOSEN, "codex"), hasFiles = false)
    val runs = card("r-runs", WorkReviewer(WorkReview.RUNS, "codex", since = nowMs - 65_000L))
    val ended = card("r-ended", WorkReviewer(WorkReview.ENDED, "codex", findings = 3))
    val signIn = card("r-signin", WorkReviewer(WorkReview.CANNOT, "codex", reason = "Codex is not signed in."), signIn = true)
    val reviewThread = card("r-target", null, hasFiles = false, target = ReviewTargetInfo("t-main", "0.1.9: Send now", findings = 3))

    for (mode in listOf(KitMode.Light, KitMode.Dark)) {
      runDesktopComposeUiTest(width = 1460, height = 580) {
        setContent {
          BoardFrame(mode, "j3-board", "J3 · Reviewer states (340px)") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
              Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ColumnShot("None", 340, 220, none)
                ColumnShot("Chosen · changes", 340, 220, chosen)
                ColumnShot("Chosen · no changes", 340, 220, noChanges)
                ColumnShot("Running", 340, 220, runs)
              }
              Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ColumnShot("Ended · 3 findings", 340, 220, ended)
                ColumnShot("Cannot · sign in", 340, 220, signIn)
                ColumnShot("Review thread", 340, 220, reviewThread)
              }
            }
          }
        }
        onNodeWithText("Review now").assertExists()
        onNodeWithText("no changes yet").assertExists()
        onNodeWithText("Reviewing").assertExists()
        onNodeWithContentDescription("Stop the review").assertExists()
        onNodeWithContentDescription("Review again").assertExists()
        onNodeWithText("Sign in").assertExists()
        onNodeWithText("Reviews").assertExists()
        capture("j3-board", "joined-j3-${mode.name.lowercase()}")
      }
    }
  }

  @Test
  fun `J4 narrow 240px and expanded folds at 340px with live data - light, dark, and high contrast`() {
    val full = baseWorking("t-full", "Claude Code", WorkStep("s1", "./bazel.cmd test //plugins/j3:j3-tests_test", command = true, since = nowMs - 14_000L))
    val liveActions = DetailsActions(
      live = LiveActions(
        groupFolded = { it != LiveGroup.Background },
        itemOpen = { false },
      ),
    )
    for (mode in listOf(KitMode.Light, KitMode.Dark, KitMode.HighContrast)) {
      runDesktopComposeUiTest(width = 720, height = 1260) {
        setContent {
          BoardFrame(mode, "j4-board", "J4 · 240px narrow & 340px all folds open") {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
              ColumnShot("240px narrow", 240, 1160, full, folded = DEFAULT_FOLDED, actions = liveActions)
              ColumnShot("340px expanded folds", 340, 1160, full, folded = emptySet(), actions = liveActions)
            }
          }
        }
        // Expand Files, Ended, and Left open in earlier turns in the 340px panel to verify J4.
        onAllNodesWithContentDescription("Files, collapsed")[1].performClick()
        onAllNodesWithContentDescription("Ended, 2, collapsed")[1].performClick()
        onAllNodesWithContentDescription("Left open in earlier turns, 1, collapsed")[1].performClick()
        onNodeWithText("DetailsJoinedView.kt").assertExists()
        onNodeWithText("Spec Reviewer").assertExists()
        onNodeWithText("Re-check Linux timings").assertExists()
        onNodeWithText("Clear").assertExists()
        // Board bullets: narrow 240 shows "84k of 200k" & "12 skills" (without turn / agent prefix);
        // open Notes shows "Decision" and "Open" labels; "..." menu button exists on both 240 and 340!
        onNodeWithContentDescription("Usage, collapsed, 84k of 200k").assertExists()
        onNodeWithContentDescription("Agent setup, collapsed, 12 skills").assertExists()
        onNodeWithText("Decision").assertExists()
        assertTrue(onAllNodesWithText("Open").fetchSemanticsNodes().size >= 2)
        assertEquals(2, onAllNodesWithContentDescription("Folder actions").fetchSemanticsNodes().size)
        onNodeWithText("Open notes").assertExists()
        onNodeWithText("Account limits").assertExists()
        assertEquals(2, onAllNodesWithText("Opus 4.1").fetchSemanticsNodes().size)
        capture("j4-board", "joined-j4-${mode.name.lowercase()}")
      }
    }
  }

  @Test
  fun `review 7 UI checks - reply ended omits writing, full multiline ask, failed check jumps to call, files show docs and overflow, 3rd command reachable, setup and snapshots`() {
    val manyChanged = (1..14).map { ChangedFileRow("src/File$it.kt", it, 1) }
    val docs = listOf(DocumentRow("Design notes", "docs/design.md", 1, j3.threads.DocState.THERE))
    val threeCommands = Workspace(
      rows = workspace.rows,
      folder = workspace.folder,
      commands = listOf(
        CommandRow("Test", "./test", null),
        CommandRow("Build", "./build", null),
        CommandRow("Lint", "./lint", terminal = 42),
      ),
      checkoutBranch = "main",
    )
    var jumpedTo: String? = null
    var reviewedAgain = 0
    val fullCmd = "line1 --flag\nline2 --more " + "x".repeat(130)
    val facts1 = DetailsFacts(
      title = "Thread 1", threadId = "t-1", started = true,
      activity = ActivityHeader("Working in background", DotState.Working, "Turn 2"),
      live = LiveGroups(reply = true, background = null, ended = null, emptyLine = false, header = "Working in background", headerLine = "The reply ended 2m ago."),
      workspace = threeCommands,
      documents = docs,
      changedFiles = manyChanged,
      setup = setup,
      snapshots = Snapshots(snaps.rows, older = 3, whyNotCompare = null, whyNotRestore = null),
      work = ThreadWork(
        checks = WorkCheck("Test", passed = false, exitCode = 1, at = nowMs - 10_000L, key = "tool-fail-9"),
        files = WorkFiles(14, 105, 14),
        reviewer = WorkReviewer(WorkReview.ENDED, "codex", findings = 1),
      ),
      reviewThreadId = "rev-old",
    )
    val actions = DetailsActions(
      showInThread = { jumpedTo = it },
      reviewAgain = { reviewedAgain++ },
    )

    runDesktopComposeUiTest(width = 360, height = 1100) {
      setContent {
        BoardFrame(KitMode.Light, "r7-check", "Review 7 checks") {
          ColumnShot("Review 7", 340, 1020, facts1, folded = emptySet(), actions = actions)
        }
      }
      // Point 11: reply ended must NOT say "Writing the answer"; shows live.headerLine instead.
      onNodeWithText("Writing the answer").assertDoesNotExist()
      onNodeWithText("The reply ended 2m ago.").assertExists()
      // Point 12: failed check Show jumps to check.key.
      onAllNodesWithText("Show")[0].performClick()
      assertEquals("tool-fail-9", jumpedTo)
      // Point 3: Review again invokes reviewAgain (separate from startReview).
      onNodeWithContentDescription("Review again").performClick()
      assertEquals(1, reviewedAgain)
      // Point 16: Files shows both changed files with "Show all (2 more)" AND documents independently!
      onNodeWithContentDescription("Files, collapsed").performClick()
      onNodeWithText("Show all (2 more)").assertExists()
      onNodeWithText("Design notes").assertExists()
      // Point 17: running 3rd command ("Lint") is visible even before expanding!
      onNodeWithText("Lint").assertExists()
      // Point 18: Snapshots total includes older (2 + 3 = 5) and Agent setup uses SetupBody (Skills group visible).
      onNodeWithText("5").assertExists()
      onNodeWithText("3 older").assertExists()
      onNodeWithText("Skills").assertExists()
    }

    // Weak-test mend: start with THREE IDLE commands -> expand -> run 3rd -> collapse -> 3rd stays visible while running -> stop it!
    val threeIdle = Workspace(
      rows = workspace.rows,
      folder = workspace.folder,
      commands = listOf(
        CommandRow("Test", "./test", null),
        CommandRow("Build", "./build", null),
        CommandRow("Lint", "./lint", null),
      ),
      checkoutBranch = "main",
    )
    var lintRunning by androidx.compose.runtime.mutableStateOf(false)
    val ranCommands = mutableListOf<String>()
    val stoppedCommands = mutableListOf<String>()
    val foldMap = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()
    var activeThread by androidx.compose.runtime.mutableStateOf("t-cmd-1")

    runDesktopComposeUiTest(width = 360, height = 900) {
      setContent {
        val cmds = threeIdle.copy(
          commands = threeIdle.commands.map { c -> if (c.name == "Lint" && lintRunning) c.copy(terminal = 42) else c },
        )
        val f = DetailsFacts(
          title = "Thread", threadId = activeThread, started = true,
          activity = ActivityHeader("Done", DotState.Idle, "Turn 2"),
          workspace = cmds,
          changedFiles = changedFiles,
          work = ThreadWork(files = WorkFiles(3, 10, 2)),
        )
        val acts = DetailsActions(
          groupOpen = { g, d -> foldMap["$activeThread|$g"] ?: d },
          toggleGroup = { g, d -> val k = "$activeThread|$g"; foldMap[k] = !(foldMap[k] ?: d) },
          runCommand = { r -> ranCommands += r.name; if (r.name == "Lint") lintRunning = true },
          stopCommand = { r -> stoppedCommands += r.name; if (r.name == "Lint") lintRunning = false },
        )
        BoardFrame(KitMode.Light, "cmd-fold-check", "Commands & per-thread folds") {
          ColumnShot("Idle commands", 340, 820, f, folded = DEFAULT_FOLDED, actions = acts)
        }
      }
      // Initially 3rd idle command ("Lint") is hidden until user expands "Commands".
      onNodeWithText("Lint").assertDoesNotExist()
      onNodeWithText("Commands").performClick()
      onNodeWithText("Lint").assertExists()
      // Run 3rd command -> collapse -> still visible while running -> stop it!
      onNodeWithText("Lint").performClick()
      assertEquals(listOf("Lint"), ranCommands)
      onNodeWithText(detailsText("project.hideCommands")).performClick()
      onNodeWithText("Lint").assertExists()
      onNodeWithText("Lint").performClick()
      assertEquals(listOf("Lint"), stoppedCommands)
      onNodeWithText("Lint").assertDoesNotExist()

      // A15: per-thread fold state survives switching from thread A to thread B and back to A!
      onNodeWithContentDescription("Files, collapsed").performClick()
      onNodeWithText("DetailsJoinedView.kt").assertExists()
      activeThread = "t-cmd-2"
      waitForIdle()
      onNodeWithText("DetailsJoinedView.kt").assertDoesNotExist()
      activeThread = "t-cmd-1"
      waitForIdle()
      onNodeWithText("DetailsJoinedView.kt").assertExists()
    }

    // A13: expired limit (isLimited=false, outcome=LIMITED) hides "Usage limit reached" and Change agent!
    val expiredLimit = DetailsFacts(
      title = "Expired", threadId = "t-exp", started = true,
      activity = ActivityHeader("Idle", DotState.Idle, "Turn 1"),
      isLimited = false,
      outcome = j3.threads.TurnOutcome.LIMITED,
    )
    runDesktopComposeUiTest(width = 360, height = 360) {
      setContent {
        BoardFrame(KitMode.Light, "r7-expired", "Expired limit") {
          ColumnShot("Expired", 340, 280, expiredLimit, actions = DetailsActions(changeAgent = {}))
        }
      }
      onNodeWithText("Usage limit reached", substring = true).assertDoesNotExist()
      onNodeWithText("Change agent").assertDoesNotExist()
    }

    // Point 5 + Point 4: multiline fullCode is shown in AskBox, and failed turn never shows "Try again".
    val askFacts = DetailsFacts(
      title = "Ask", threadId = "t-ask", started = true,
      needsYou = NeedsYou("p1", "Run", "line1 --flag", "in checkout", "2s", null, null, fullCode = fullCmd),
      activity = ActivityHeader("Waits for you", DotState.Waiting, "Turn 1"),
    )
    val failedNoRetry = DetailsFacts(
      title = "Fail", threadId = "t-fail", started = true,
      activity = ActivityHeader("Failed", DotState.Failed, "Turn 1"),
      failedProblem = "Crash",
      outcome = j3.threads.TurnOutcome.FAILED,
    )
    runDesktopComposeUiTest(width = 720, height = 400) {
      setContent {
        BoardFrame(KitMode.Light, "r7-ask-fail", "Ask & Failed") {
          Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ColumnShot("Ask", 340, 320, askFacts, actions = DetailsActions())
            ColumnShot("Failed no retry", 340, 320, failedNoRetry, actions = DetailsActions())
          }
        }
      }
      onNodeWithText(fullCmd).assertExists()
      onNodeWithText("Try again").assertDoesNotExist()
    }
  }

  private fun realSizeFacts(): DetailsFacts {
    val manySkills = (1..28).map { i ->
      SetupRow(
        name = when (i) {
          1 -> "verification-before-completion"
          2 -> "systematic-debugging"
          3 -> "frontend-design"
          else -> "skill-workflow-helper-$i"
        },
        detail = if (i <= 3) "Check outputs and evidence before claiming completion" else "",
        source = if (i % 3 == 0) "Project" else if (i % 2 == 0) "Plugin superpowers" else "User",
      )
    }
    val fullSetup = Setup(
      agent = "Claude Code",
      groups = listOf(
        SetupGroupView(
          SetupGroup.INSTRUCTIONS, SetupGroup.INSTRUCTIONS.title, 3,
          listOf(
            SetupRow("CLAUDE.md", detail = "Repository coding and testing rules", source = "Project"),
            SetupRow("AGENTS.md", detail = "Workspace agent guidance", source = "Project"),
            SetupRow("~/.claude/CLAUDE.md", detail = "Personal preferences", source = "User"),
          ),
          collapsed = false,
        ),
        SetupGroupView(SetupGroup.SKILLS, SetupGroup.SKILLS.title, 28, manySkills, collapsed = false),
        SetupGroupView(
          SetupGroup.COMMANDS, SetupGroup.COMMANDS.title, 4,
          listOf(
            SetupRow("/review-branch", detail = "Review branch changes against main", source = "Project"),
            SetupRow("/release-notes", detail = "Draft release notes", source = "Project"),
            SetupRow("/bench-suite", detail = "Run performance checks", source = "User"),
            SetupRow("/clean-worktrees", detail = "Remove merged worktrees", source = "User"),
          ),
          collapsed = true,
        ),
        SetupGroupView(
          SetupGroup.PLUGINS, SetupGroup.PLUGINS.title, 3,
          listOf(
            SetupRow("superpowers", detail = "Structured brainstorming, TDD, and review", source = "User"),
            SetupRow("kotlin-lsp-helpers", detail = "Symbol navigation helpers", source = "Project"),
            SetupRow("git-release-kit", detail = "Tag and changelog automation", source = "User"),
          ),
          collapsed = true,
        ),
        SetupGroupView(
          SetupGroup.MCP, SetupGroup.MCP.title, 3,
          listOf(
            SetupRow("j3", detail = "Thread notes, browser, and review tools", source = "j3"),
            SetupRow("github-issues", detail = "Issue search and project board queries", source = "User"),
            SetupRow("postgres-readonly-staging", detail = "Read-only schema inspection", source = "Project"),
          ),
          collapsed = true,
        ),
        SetupGroupView(
          SetupGroup.HOOKS, SetupGroup.HOOKS.title, 2,
          listOf(
            SetupRow("PreToolUse · Bash", detail = "Block destructive git commands", source = "Project"),
            SetupRow("PostToolUse · Edit", detail = "Verify trailing newline", source = "User"),
          ),
          collapsed = true,
        ),
        SetupGroupView(
          SetupGroup.SUBAGENTS, SetupGroup.SUBAGENTS.title, 3,
          listOf(
            SetupRow("code-reviewer", detail = "Reviews architecture, tests, and maintainability", source = "Plugin superpowers"),
            SetupRow("spec-reviewer", detail = "Checks implementation against specification", source = "Plugin superpowers"),
            SetupRow("database-migration-verifier", detail = "Verifies reversible SQL migrations", source = "Project"),
          ),
          collapsed = true,
        ),
      ),
      used = setOf("verification-before-completion", "superpowers:systematic-debugging", "frontend-design"),
      missing = listOf(".env.local", "CLAUDE.local.md"),
      summary = "3 instructions · 28 skills",
      folder = Path.of("/Users/d1m1tr1/XcodeProjects/j3-nav/.claude"),
      cli = "claude",
    )
    val manySnaps = Snapshots(
      rows = listOf(
        SnapRow(312, "Turn 312", "before “fix snapshot turn width and setup stacking”", "2m"),
        SnapRow(311, "Turn 311", "before “check narrow 240px reference rows”", "14m"),
        SnapRow(310, "Turn 310", "before “add coalesced git cache tests”", "1h"),
        SnapRow(309, "Turn 309", "before “update reviewer restart guard”", "2h"),
        SnapRow(300, "Turn 300", "before “migrate translator usage events”", "3h"),
        SnapRow(1, "Start", "the folder before the first message", "1d"),
      ),
      older = 89,
      whyNotCompare = null,
      whyNotRestore = null,
    )
    return baseWorking(
      "t-real",
      "Claude Code",
      WorkStep("s1", "./bazel.cmd test //plugins/j3:j3-tests_test --cache_test_results=no", command = true, since = nowMs - 14_000L),
    ).copy(
      setup = fullSetup,
      snapshots = manySnaps,
      notes = NotesRow(
        "2 decisions · 3 open",
        "2 decisions · 3 open · kept by the agent",
        kept = true,
        decisionItems = listOf("Use quiet cards instead of divider lines", "Keep setup groups vertically stacked with Kit spacing"),
        openItems = listOf("Verify 340px and 240px with real-size setup and snapshots", "Check four-digit turn labels and large text"),
      ),
      usage = UsageFacts(
        74, "148k", "of 200k", emptyList(), command = "usage", summary = "148k of 200k",
        grid = listOf(FactRow("This turn", "24k"), FactRow("This thread", "312 turns")),
      ),
      thread = listOf(
        FactRow("Agent", "Claude Code", "· 1.0.48"),
        FactRow("Model", "Opus 4.1"),
        FactRow("Mode", "Full access"),
        FactRow("Started", "yesterday 14:12"),
        FactRow("Turns", "312"),
      ),
    )
  }

  private fun androidx.compose.ui.semantics.SemanticsNode.hasTextOverflow(): Boolean {
    val getLayout = config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) ?: return false
    val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
    getLayout.action?.invoke(results)
    return results.any { it.hasVisualOverflow || it.didOverflowWidth }
  }

  @Test
  fun `SetupBody groups and missing-files card never overlap and stand in order when open or closed`() {
    val real = realSizeFacts()
    runDesktopComposeUiTest(width = 380, height = 2600) {
      setContent {
        BoardFrame(KitMode.Light, "setup-order", "Setup order") {
          ColumnShot("Real size 340px", 340, 2500, real, folded = emptySet())
        }
      }
      fun assertSetupOrder() {
        waitForIdle()
        val missing = onNodeWithText("Copy now").fetchSemanticsNode().boundsInRoot
        val groups = listOf("Instructions", "Skills", "Commands", "Plugins", "MCP servers", "Hooks", "Subagents")
          .map { name -> name to onNodeWithContentDescription("$name, ", substring = true).fetchSemanticsNode().boundsInRoot }
        assertTrue(
          missing.bottom <= groups.first().second.top + 0.5f,
          "Missing-files card (bottom=${missing.bottom}) overlaps first setup group ${groups.first().first} (top=${groups.first().second.top})",
        )
        for (i in 0 until groups.lastIndex) {
          val (nameA, rectA) = groups[i]
          val (nameB, rectB) = groups[i + 1]
          assertTrue(
            rectA.bottom <= rectB.top + 0.5f,
            "Setup group $nameA (bottom=${rectA.bottom}) overlaps $nameB (top=${rectB.top})",
          )
        }
      }

      // Default open/closed mix (Instructions + Skills open, others closed).
      assertSetupOrder()
      // Open MCP servers and Subagents, collapse Skills -> still strictly ordered and non-overlapping!
      onNodeWithContentDescription("MCP servers, ", substring = true).performClick()
      onNodeWithContentDescription("Subagents, ", substring = true).performClick()
      onNodeWithContentDescription("Skills, ", substring = true).performClick()
      assertSetupOrder()
    }
  }

  @Test
  fun `Snapshots 3- and 4-digit turns and key columns never clip, align cleanly, and render real-size 340px and 240px shots`() {
    val real = realSizeFacts()
    val fourDigitSnaps = real.copy(
      snapshots = Snapshots(
        rows = listOf(
          SnapRow(1234, "Turn 1234", "before “verify four-digit turn alignment”", "1m"),
          SnapRow(309, "Turn 309", "before “verify three-digit turn alignment”", "5m"),
          SnapRow(300, "Turn 300", "before “check second three-digit row”", "12m"),
          SnapRow(1, "Start", "the folder before the first message", "1d"),
        ),
        older = 91,
        whyNotCompare = null,
        whyNotRestore = null,
      ),
    )

    // 1. Snapshots: 3- and 4-digit turns (also at larger fontScale = 1.25f) must NOT clip and descriptions must align!
    val snapsAndKeysOpen = setOf(BlockId.SETUP.name)
    for (fontScale in listOf(1.0f, 1.25f)) {
      runDesktopComposeUiTest(width = 380, height = 2200) {
        setContent {
          val kit = kitValues(KitMode.Light)
          JewelTheme(testTheme(kit), swingCompatMode = false) {
            CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f, fontScale = fontScale)) {
              Box(Modifier.size(340.dp, 2100.dp)) {
                DetailsJoinedPanel(fourDigitSnaps, folded = snapsAndKeysOpen, actions = DetailsActions(), nowMs = nowMs)
              }
            }
          }
        }
        waitForIdle()
        val turnLabels = listOf("Turn 1234", "Turn 309", "Turn 300", "Start")
        val descLabels = fourDigitSnaps.snapshots!!.rows.map { it.what }
        val descLefts = mutableListOf<Float>()
        for (i in turnLabels.indices) {
          val turnNode = onNodeWithText(turnLabels[i], useUnmergedTree = true).fetchSemanticsNode()
          val descNode = onNodeWithText(descLabels[i], useUnmergedTree = true).fetchSemanticsNode()
          assertTrue(
            !turnNode.hasTextOverflow(),
            "Snapshot turn '${turnLabels[i]}' clipped at fontScale=$fontScale (bounds=${turnNode.boundsInRoot})",
          )
          assertTrue(
            turnNode.boundsInRoot.right <= descNode.boundsInRoot.left + 0.5f,
            "Snapshot turn '${turnLabels[i]}' (right=${turnNode.boundsInRoot.right}) overlaps description (left=${descNode.boundsInRoot.left})",
          )
          descLefts += descNode.boundsInRoot.left
        }
        for (left in descLefts) {
          assertEquals(descLefts.first(), left, 1.0f, "Snapshot descriptions must align vertically at fontScale=$fontScale: $descLefts")
        }
        // Audit check: ResultsCard & SimpleKv keys must also never clip at larger fontScale!
        for (keyLabel in listOf("Checks", "Files", "Reviewer", "Thread", "Decision", "This turn", "This thread")) {
          val keyNode = onAllNodesWithText(keyLabel).fetchSemanticsNodes().first()
          assertTrue(!keyNode.hasTextOverflow(), "Key '$keyLabel' clipped at fontScale=$fontScale (bounds=${keyNode.boundsInRoot})")
        }
      }
    }

    // 2. Real-size screenshots at 340px and 240px in Light and Dark with every section open!
    val realLiveActions = DetailsActions(
      live = LiveActions(groupFolded = { false }, itemOpen = { false }),
    )
    for (mode in listOf(KitMode.Light, KitMode.Dark)) {
      runDesktopComposeUiTest(width = 660, height = 3500) {
        setContent {
          BoardFrame(mode, "realsize-board", "Real-size Details (all sections open)") {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
              ColumnShot("240px all open", 240, 3400, real, folded = emptySet(), actions = realLiveActions)
              ColumnShot("340px all open", 340, 3400, real, folded = emptySet(), actions = realLiveActions)
            }
          }
        }
        // Expand Files, Ended, and Left open in earlier turns on both columns so every single section is visible!
        for (node in onAllNodesWithContentDescription("Files, collapsed").fetchSemanticsNodes().indices) {
          onAllNodesWithContentDescription("Files, collapsed")[0].performClick()
        }
        for (node in onAllNodesWithContentDescription("Ended, 2, collapsed").fetchSemanticsNodes().indices) {
          onAllNodesWithContentDescription("Ended, 2, collapsed")[0].performClick()
        }
        for (node in onAllNodesWithContentDescription("Left open in earlier turns, 1, collapsed").fetchSemanticsNodes().indices) {
          onAllNodesWithContentDescription("Left open in earlier turns, 1, collapsed")[0].performClick()
        }
        // Also open MCP servers and Subagents on the 340px column to inspect multiple open setup groups.
        onAllNodesWithContentDescription("MCP servers, ", substring = true)[1].performClick()
        onAllNodesWithContentDescription("Subagents, ", substring = true)[1].performClick()
        capture("realsize-board", "realsize-${mode.name.lowercase()}")
      }
    }
  }

  @Test
  fun `K3 cards - Agent and Thread cards, summaries, open hairlines, indented skills with used count, narrow 240, and four agents`() {
    val claude = realSizeFacts().copy(
      agentId = "claude",
      agentName = "Claude Code",
      thread = listOf(
        FactRow("Agent", "Claude Code"),
        FactRow("Version", "1.0.48"),
        FactRow("Model", "Opus · High"),
        FactRow("Mode", "Supervised"),
        FactRow("Started", "yesterday 14:12"),
        FactRow("Turns", "312"),
      ),
    )
    val codex = realSizeFacts().copy(
      threadId = "t-k3-codex",
      agentId = "codex",
      agentName = "Codex",
      setup = realSizeFacts().setup!!.copy(agent = "Codex", missing = emptyList(), groups = realSizeFacts().setup!!.groups.take(2).map {
        if (it.group == SetupGroup.SKILLS) it.copy(count = 8, rows = it.rows.take(8)) else it
      }),
      usage = UsageFacts(89, "230k", "of 258k", emptyList(), command = null, summary = "230k of 258k", grid = listOf(FactRow("This turn", "18k"), FactRow("Thread", "12 turns"))),
      notes = NotesRow("2 open", "2 open · kept by the agent", kept = true, openItems = listOf("Check diff", "Run suite")),
      snapshots = Snapshots(realSizeFacts().snapshots!!.rows.take(3), older = 9, whyNotCompare = null, whyNotRestore = null),
      thread = listOf(
        FactRow("Agent", "Codex"),
        FactRow("Model", "GPT · Medium"),
        FactRow("Mode", "Supervised"),
        FactRow("Started", "today 10:00"),
        FactRow("Turns", "12"),
      ),
    )
    val agy = realSizeFacts().copy(
      threadId = "t-k3-agy",
      agentId = "antigravity",
      agentName = "Antigravity",
      setup = realSizeFacts().setup!!.copy(agent = "Antigravity", missing = emptyList()),
      thread = listOf(
        FactRow("Agent", "Antigravity"),
        FactRow("Model", "Gemini · High"),
        FactRow("Mode", "Full access"),
        FactRow("Started", "today 11:20"),
        FactRow("Turns", "95"),
      ),
    )
    val added = DetailsFacts(
      title = "Custom agent",
      threadId = "t-k3-added",
      started = true,
      agentId = "my-agent",
      agentName = "My agent",
      activity = ActivityHeader("Done", DotState.Idle, "Turn 3"),
      lastSaid = "Done.",
      notes = NotesRow("empty", "empty", kept = false),
      usage = null,
      setup = null,
      snapshots = Snapshots(listOf(SnapRow(3, "Turn 3", "before “last step”", "2m"), SnapRow(1, "Start", "the folder before the first message", "9m")), older = 1, whyNotCompare = null, whyNotRestore = null),
      thread = listOf(
        FactRow("Agent", "My agent"),
        FactRow("Started", "today 12:00"),
        FactRow("Turns", "3"),
      ),
    )

    // 1. Closed state: Agent card head + summaries + ZERO hairlines + narrow 240 Notes/Usage short forms + minimal agent.
    runDesktopComposeUiTest(width = 380, height = 1000) {
      setContent {
        BoardFrame(KitMode.Light, "k3-closed-check", "K3 closed") {
          ColumnShot("340px closed", 340, 920, claude, folded = DEFAULT_FOLDED)
        }
      }
      onNodeWithTag("k3-agent-card").assertExists()
      onNodeWithTag("k3-thread-card").assertExists()
      // Agent setup summary is ONLY "28 skills" (agent name is in the Agent card head).
      onNodeWithContentDescription("Agent setup, collapsed, 28 skills").assertExists()
      // Thread info summary is permission mode ("Supervised").
      onNodeWithContentDescription("Thread info, collapsed, Supervised").assertExists()
      // Closed rows have NO hairlines.
      assertEquals(0, onAllNodesWithTag("k3-hairline").fetchSemanticsNodes().size)
    }

    // 2. Open state: hairlines above/below open sections (none at card edge), Skills says "28 · 2 used here",
    //    indented hierarchy (section < group < leaf), Model & Agent omitted from Thread info when shown in head, Version & Mode kept!
    runDesktopComposeUiTest(width = 380, height = 2600) {
      val onlySetupAndSnaps = DEFAULT_FOLDED - BlockId.SETUP.name - BlockId.SNAPSHOTS.name
      setContent {
        BoardFrame(KitMode.Light, "k3-open-check", "K3 open") {
          ColumnShot("340px setup & snaps open", 340, 2500, claude, folded = onlySetupAndSnaps)
        }
      }
      // 1 hairline above Agent setup (last in Agent card -> none below) + 2 hairlines around Snapshots (middle in Thread card) = 3!
      assertEquals(3, onAllNodesWithTag("k3-hairline").fetchSemanticsNodes().size)
      // Skills group header says "28 · 3 used here" and items are indented further than groups!
      onNodeWithText("28 · 3 used here").assertExists()
      val setupHead = onNodeWithText("Agent setup", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
      val skillsHead = onNodeWithText("Skills", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
      val leafItem = onNodeWithText("verification-before-completion", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
      assertTrue(skillsHead.left > setupHead.left + 8f, "Setup group must be indented past section head ($setupHead vs $skillsHead)")
      assertTrue(leafItem.left >= skillsHead.left, "Setup item must align at or past group text indent ($skillsHead vs $leafItem)")
    }

    // 3. Thread info omits Agent & Model when shown in Agent card head, keeps Version/Mode/Started/Turns;
    //    minimal agent shows ONLY head in Agent card and "3 turns" in Thread info; 240px Notes shows only open count!
    runDesktopComposeUiTest(width = 660, height = 1400) {
      setContent {
        BoardFrame(KitMode.Light, "k3-rules-check", "K3 rules") {
          Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ColumnShot("Claude Thread info open", 340, 1300, claude, folded = DEFAULT_FOLDED - BlockId.THREAD.name)
            ColumnShot("240px narrow & added", 240, 1300, claude, folded = DEFAULT_FOLDED)
          }
        }
      }
      // In Claude Thread info: Version & Supervised stay, duplicate Model row omitted (Opus · High appears only in the two Agent card heads = 2)!
      onNodeWithText("1.0.48").assertExists()
      assertEquals(2, onAllNodesWithText("Opus · High").fetchSemanticsNodes().size)
      // At 240px narrow: Usage omits turn, Notes shows ONLY open count ("3 open").
      onNodeWithContentDescription("Usage, collapsed, 148k of 200k").assertExists()
      onNodeWithContentDescription("Notes, collapsed, 3 open").assertExists()
    }

    runDesktopComposeUiTest(width = 380, height = 700) {
      setContent {
        BoardFrame(KitMode.Light, "k3-added-check", "K3 added") {
          ColumnShot("Added agent", 340, 620, added, folded = DEFAULT_FOLDED)
        }
      }
      onNodeWithTag("k3-agent-card").assertExists()
      onNodeWithText("My agent").assertExists()
      onNodeWithText("Usage").assertDoesNotExist()
      onNodeWithText("Agent setup").assertDoesNotExist()
      onNodeWithContentDescription("Thread info, collapsed, 3 turns").assertExists()
    }

    // 4. K3 captures: 340px and 240px, Light & Dark, closed & all open, for Claude Code, Codex, Antigravity, and added agent!
    val realLiveActions = DetailsActions(live = LiveActions(groupFolded = { false }, itemOpen = { false }))
    for (mode in listOf(KitMode.Light, KitMode.Dark)) {
      runDesktopComposeUiTest(width = 1480, height = 1100) {
        setContent {
          BoardFrame(mode, "k3-closed-board", "K3 · Four agents closed (340px) & Claude narrow (240px)") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
              ColumnShot("Claude Code · 340px", 340, 1000, claude, folded = DEFAULT_FOLDED, actions = realLiveActions)
              ColumnShot("Codex · 340px", 340, 1000, codex, folded = DEFAULT_FOLDED, actions = realLiveActions)
              ColumnShot("Antigravity · 340px", 340, 1000, agy, folded = DEFAULT_FOLDED, actions = realLiveActions)
              ColumnShot("Added agent · 340px", 340, 1000, added, folded = DEFAULT_FOLDED)
            }
          }
        }
        capture("k3-closed-board", "k3-four-closed-${mode.name.lowercase()}")
      }
      runDesktopComposeUiTest(width = 960, height = 2700) {
        setContent {
          BoardFrame(mode, "k3-open-board", "K3 · Claude Code 240px closed, 240px open & 340px open") {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
              ColumnShot("240px closed", 240, 2600, claude, folded = DEFAULT_FOLDED, actions = realLiveActions)
              ColumnShot("240px all open", 240, 2600, claude, folded = emptySet(), actions = realLiveActions)
              ColumnShot("340px all open", 340, 2600, claude, folded = emptySet(), actions = realLiveActions)
            }
          }
        }
        capture("k3-open-board", "k3-claude-open-${mode.name.lowercase()}")
      }
      runDesktopComposeUiTest(width = 1120, height = 2200) {
        setContent {
          BoardFrame(mode, "k3-others-open-board", "K3 · Codex, Antigravity & Added agent all open (340px)") {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
              ColumnShot("Codex · all open", 340, 2100, codex, folded = emptySet(), actions = realLiveActions)
              ColumnShot("Antigravity · all open", 340, 2100, agy, folded = emptySet(), actions = realLiveActions)
              ColumnShot("Added agent · all open", 340, 2100, added, folded = emptySet())
            }
          }
        }
        capture("k3-others-open-board", "k3-others-open-${mode.name.lowercase()}")
      }
    }
  }

  @Test
  fun `K3 review mends 1 to 6 - long agent name, long source, capped Usage key, spoken names, and stable section keys`() {
    val longAgent = "Super long custom enterprise coding agent display name"
    val longSource = "Plugin organization-super-long-workflow-plugin-name"
    val longUsageAgent = "Very long custom enterprise agent name here"
    val edgeSetup = realSizeFacts().setup!!.copy(
      agent = longAgent,
      missing = emptyList(),
      groups = listOf(
        SetupGroupView(
          SetupGroup.SKILLS, SetupGroup.SKILLS.title, 28,
          listOf(
            SetupRow("verification-before-completion", detail = "Check outputs before claiming done", source = longSource),
          ) + (2..28).map { i -> SetupRow("skill-workflow-helper-$i", detail = "Helper $i", source = "User") },
          collapsed = false,
        ),
        SetupGroupView(
          SetupGroup.COMMANDS, SetupGroup.COMMANDS.title, 2,
          listOf(SetupRow("/review-branch", detail = "Review branch changes", source = "Project")),
          collapsed = true,
        ),
      ),
      used = setOf("verification-before-completion", "organization-super-long-workflow-plugin-name:verification-before-completion"),
    )
    val twoAgentUsage = UsageFacts(
      62, "124k", "of 200k · $longAgent", emptyList(), command = "usage", summary = "124k of 200k",
      grid = listOf(
        FactRow("This turn", "18k"),
        FactRow(longUsageAgent, "$1.24", "· 12 turns"),
        FactRow("Codex", "$0.40", "· 4 turns"),
      ),
    )
    val baseEdge = realSizeFacts().copy(
      threadId = "t-k3-edge",
      agentId = "custom-long",
      agentName = longAgent,
      usage = twoAgentUsage,
      setup = edgeSetup,
      thread = listOf(
        FactRow("Agent", longAgent),
        FactRow("Model", "Opus · High"),
        FactRow("Mode", "Supervised"),
        FactRow("Started", "today 14:00"),
        FactRow("Turns", "16"),
      ),
    )

    // Points 1, 2, 3, 4, 5 at narrow 240px width!
    runDesktopComposeUiTest(width = 280, height = 2200) {
      setContent {
        BoardFrame(KitMode.Light, "k3-edge-240", "K3 edge 240") {
          ColumnShot("240px edge", 240, 2100, baseEdge, folded = emptySet())
        }
      }
      waitForIdle()

      // Point 1: long agent name leaves a readable share for model & spoken head says both in full.
      val headNode = onNodeWithContentDescription("$longAgent · Opus · High").fetchSemanticsNode()
      assertTrue(headNode.boundsInRoot.width > 0f)
      val modelNode = onNodeWithText("Opus · High", useUnmergedTree = true).fetchSemanticsNode()
      assertTrue(modelNode.boundsInRoot.width >= 48f, "Model must keep a readable share at 240px, got ${modelNode.boundsInRoot.width}")

      // Point 2: long source cannot squeeze setup item name; source <= ~42% of row, name keeps readable width.
      val nameNode = onNodeWithText("verification-before-completion", useUnmergedTree = true).fetchSemanticsNode()
      val sourceNode = onNodeWithText("organization-super-long-workflow-plugin-name", substring = true, useUnmergedTree = true).fetchSemanticsNode()
      val rowWidth = 240f - 16f - 16f // card inner width
      assertTrue(nameNode.boundsInRoot.width >= 55f, "Setup name squeezed by long source: ${nameNode.boundsInRoot.width}")
      assertTrue(sourceNode.boundsInRoot.width <= rowWidth * 0.45f, "Long source took too much width: ${sourceNode.boundsInRoot.width} of $rowWidth")

      // Point 3: Usage key column capped around 45% so numbers stay readable.
      val usageKeyNode = onNodeWithText(longUsageAgent, useUnmergedTree = true).fetchSemanticsNode()
      val usageValNode = onNodeWithText("$1.24 · 12 turns", useUnmergedTree = true).fetchSemanticsNode()
      assertTrue(usageKeyNode.boundsInRoot.width <= rowWidth * 0.48f, "Usage key column not capped: ${usageKeyNode.boundsInRoot.width}")
      assertTrue(usageValNode.boundsInRoot.width >= 60f, "Usage value squeezed: ${usageValNode.boundsInRoot.width}")

      // Point 4: spoken name of setup row includes name, source, description, and "used here"; Commands includes "From the agent".
      onNodeWithContentDescription("verification-before-completion", substring = true).assertExists()
      val setupSpoken = onNodeWithContentDescription("Check outputs before claiming done", substring = true).fetchSemanticsNode()
        .config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription)!!.single()
      assertTrue("used here" in setupSpoken, setupSpoken)
      onNodeWithContentDescription("Commands, 2, collapsed, From the agent").assertExists()

      // Point 5: Snapshots spoken names for Compare and Go back (Turn 312 & Start).
      onNodeWithContentDescription("Compare turn 312 with now").assertExists()
      onNodeWithContentDescription("Compare start with now").assertExists()
      onNodeWithContentDescription("Go back to before turn 312").assertExists()
      onNodeWithContentDescription("Go back to start").assertExists()
    }

    // Point 6: when Usage appears during the first turn, Agent setup preserves open groups and "Show more"!
    var withUsage by androidx.compose.runtime.mutableStateOf(false)
    runDesktopComposeUiTest(width = 380, height = 2200) {
      setContent {
        val current = if (withUsage) baseEdge else baseEdge.copy(usage = null)
        BoardFrame(KitMode.Light, "k3-stable-keys", "K3 stable keys") {
          ColumnShot("Stable keys", 340, 2100, current, folded = emptySet())
        }
      }
      // Open Commands group and expand Skills ("Show 23 more") while Usage is absent.
      onNodeWithContentDescription("Commands, 2, collapsed, From the agent").performClick()
      onNodeWithText("/review-branch", useUnmergedTree = true).assertExists()
      onNodeWithText("Show 23 more").performClick()
      onNodeWithText("skill-workflow-helper-28", useUnmergedTree = true).assertExists()

      // Now Usage arrives -> Agent setup moves to 2nd position in AgentCard, MUST NOT lose open Commands or expanded Skills!
      withUsage = true
      waitForIdle()
      onNodeWithText("Usage").assertExists()
      onNodeWithText("/review-branch", useUnmergedTree = true).assertExists()
      onNodeWithText("skill-workflow-helper-28", useUnmergedTree = true).assertExists()
    }

    // Edge-case pictures at 240px and 340px in Light and Dark (very long agent name, long sources, two agents in Usage)!
    for (mode in listOf(KitMode.Light, KitMode.Dark)) {
      runDesktopComposeUiTest(width = 660, height = 1900) {
        setContent {
          BoardFrame(mode, "k3-edge-board", "K3 · Long agent name, long sources & two-agent Usage") {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
              ColumnShot("240px all open", 240, 1800, baseEdge, folded = emptySet())
              ColumnShot("340px all open", 340, 1800, baseEdge, folded = emptySet())
            }
          }
        }
        capture("k3-edge-board", "k3-edge-${mode.name.lowercase()}")
      }
    }
  }

  @Test
  fun `the tooltip of a setup row opens with the focus of the keyboard and not after a click`() {
    val row = SetupRow("tdd", detail = "Write the test first", source = "User", file = Path.of("/tmp/j3-none/SKILL.md"))
    val facts = realSizeFacts().copy(
      threadId = "t-tip",
      setup = realSizeFacts().setup!!.copy(missing = emptyList(), used = emptySet(), groups = listOf(SetupGroupView(SetupGroup.SKILLS, SetupGroup.SKILLS.title, 1, listOf(row), collapsed = false))),
    )
    val tip = "tdd\nUser\nWrite the test first"
    runDesktopComposeUiTest(width = 380, height = 2200) {
      setContent { BoardFrame(KitMode.Light, "tip", "Tip") { ColumnShot("Tip", 340, 2100, facts, folded = emptySet()) } }
      val said = onNodeWithContentDescription("tdd, User, Write the test first")
      said.performMouseInput { click(); moveTo(androidx.compose.ui.geometry.Offset(5f, -400f)) }
      mainClock.advanceTimeBy(2_000)
      waitForIdle()
      onAllNodesWithText(tip, useUnmergedTree = true).assertCountEquals(0)
    }
    runDesktopComposeUiTest(width = 380, height = 2200) {
      setContent { BoardFrame(KitMode.Light, "tip", "Tip") { ColumnShot("Tip", 340, 2100, facts, folded = emptySet()) } }
      onNodeWithContentDescription("tdd, User, Write the test first").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
      waitForIdle()
      onAllNodesWithText(tip, useUnmergedTree = true).assertCountEquals(1)
    }
  }
}
