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
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
        // Board bullets 1 & 2: exact Usage & Agent setup summaries at 340px.
        assertTrue(onAllNodesWithText("turn 18k · 84k of 200k").fetchSemanticsNodes().size >= 4)
        onNodeWithText("Claude Code · 12 skills").assertExists()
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
        assertTrue(onAllNodesWithText("Opus 4.1").fetchSemanticsNodes().size >= 3)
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
}
