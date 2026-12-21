package j3.dev

import com.intellij.openapi.application.EDT
import j3.J3Paths
import j3.sessions.LiveEntry
import j3.sessions.LiveKind
import j3.sessions.LiveProvider
import j3.sessions.LiveSignal
import j3.sessions.LiveState
import j3.sessions.LiveWorkState
import j3.sessions.Owner
import j3.sessions.ProcIdentity
import j3.sessions.StopAttempt
import j3.sessions.StopFailure
import j3.sessions.StopStep
import j3.sessions.apply
import j3.ui.details.ActivityHeader
import j3.ui.details.DetailsActions
import j3.ui.details.DetailsFacts
import j3.ui.details.LiveActions
import j3.ui.details.LiveGroup
import j3.ui.details.OutputView
import j3.ui.details.StepView
import j3.ui.details.StepsView
import j3.ui.details.liveGroups
import j3.ui.kit.DotState
import j3.ui.kit.KitColor
import j3.ui.kit.swingColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage
import java.time.Instant
import javax.imageio.ImageIO

/** The things of board #79 (generate.py): the release thread, its commands, its subagent and their output. */
private object Board {
  const val DEV = "npm run dev -- --port 5173 --host 127.0.0.1"
  const val GRADLE = "./gradlew :plugins:j3:test --tests 'j3.ui.chat.*' --continue --console=plain"
  const val AGENT = "Check the changelog against the tags"
  const val PYTEST = "pytest -q tests/live --maxfail=1"
  const val WATCH = "node scripts/watch-assets.mjs --out build/assets"
  const val CARGO = "cargo test -p j3-core --release"
  val DEV_OUT = listOf("  VITE v5.4.2  ready in 412 ms", "", "  ➜  Local:   http://127.0.0.1:5173/", "  ➜  press h + enter to show help",
                       "12:04:51 [vite] page reload src/cart/totals.ts", "12:06:10 [vite] hmr update /src/cart/Cart.tsx")
  val GR_OUT = listOf("> Task :plugins:j3:compileTestKotlin", "> Task :plugins:j3:test", "BackgroundLineTest > counts subagents PASSED",
                      "BackgroundStopTest > waits for the turn PASSED", "DetailsBlocksTest > keeps ended blocks PASSED", "84 tests completed, 0 failed, 3 skipped")
  val AG_STEPS = listOf(StepView(false, "Read CHANGELOG.md", "1s"), StepView(false, "git tag --list 'v0.1.*'", "0.4s"), StepView(true, "Compare 0.1.6 and 0.1.7", "2m 10s"))
}

private const val MIN = 60_000L

/**
 * `live-work-shots` (#79 Tasks 12, 13 and 15): the frames of board #79 L1 drawn by the thread list, L2 to L5 drawn by Details, and L5's Running now from made-up live
 * work, in j3 Light and j3 Dark: `dev-frame-livework-<frame>-<light|dark>.png`. No thread, no process, no signal.
 */
internal suspend fun liveWorkShots(): String {
  val owner = Owner(1, "s-1")
  val now = 60 * MIN
  fun cmd(key: String, what: String, ago: Long, identity: Boolean = true) =
    LiveEntry(key, key, LiveKind.COMMAND, LiveProvider.CLAUDE, owner, what, what, now - ago, identity = if (identity) ProcIdentity(48211, Instant.EPOCH) else null)
  fun agent(key: String, what: String, ago: Long) = LiveEntry(key, key, LiveKind.SUBAGENT, LiveProvider.CLAUDE, owner, what, what, now - ago)
  fun reply(vararg entries: LiveEntry, endedAgo: Long = 3 * MIN): LiveWorkState {
    var s = apply(LiveWorkState(), LiveSignal.TurnStarted(39, now - 60 * MIN))
    for (e in entries) s = apply(s, LiveSignal.Started(e))
    return apply(s, LiveSignal.TurnEnded(39, now - endedAgo))
  }
  fun LiveWorkState.with(vararg signals: LiveSignal) = signals.fold(this) { s, x -> apply(s, x) }

  val sec = 1_000L
  fun started(vararg entries: LiveEntry): LiveWorkState {
    var s = apply(LiveWorkState(), LiveSignal.TurnStarted(39, now - 60 * sec))
    for (e in entries) s = apply(s, LiveSignal.Started(e))
    return s
  }
  // L2, while a turn runs: the steps, then Background · 3.
  val during = started(cmd("dev", Board.DEV, 14 * MIN + 2 * sec), agent("ag", Board.AGENT, 6 * MIN + 11 * sec), cmd("gr", Board.GRADLE, 3 * MIN + 10 * sec))
  // L2, after the reply: the dev server, the subagent and the tests, which are stopping; pytest ended.
  val l2 = reply(cmd("dev", Board.DEV, 14 * MIN + 2 * sec), agent("ag", Board.AGENT, 6 * MIN + 11 * sec), cmd("gr", Board.GRADLE, 3 * MIN + 10 * sec), cmd("py", Board.PYTEST, 2 * MIN))
    .with(LiveSignal.RecordEnded("py", owner, LiveState.ENDED, 0, now - 2 * MIN + 72 * sec), LiveSignal.StopAsked("gr", owner, StopAttempt(1, StopStep.ASKED), now - 2 * sec))
  // The three that ended in L3: the watcher killed by the agent after 57m 22s (exit 137), cargo failed, pytest passed.
  fun endedThree(s: LiveWorkState) = s.with(
    LiveSignal.RecordEnded("wa", owner, LiveState.STOPPED, 137, now - 58 * MIN + 57 * MIN + 22 * sec),
    LiveSignal.RecordEnded("ca", owner, LiveState.FAILED, 101, now - 4 * MIN - 10 * sec + 2 * MIN + 3 * sec),
    LiveSignal.RecordEnded("py", owner, LiveState.ENDED, 0, now - 4 * MIN + 72 * sec))
  val three = arrayOf(cmd("wa", Board.WATCH, 58 * MIN), cmd("ca", Board.CARGO, 4 * MIN + 10 * sec), cmd("py", Board.PYTEST, 4 * MIN))
  // L3, 440 wide: two folds open; three ended, folded.
  val l3 = endedThree(reply(cmd("dev", Board.DEV, 14 * MIN + 2 * sec), agent("ag", Board.AGENT, 6 * MIN + 11 * sec), cmd("gr", Board.GRADLE, 3 * MIN + 10 * sec), *three))
  // L3, nothing runs any more: Background · 0 with its line, Ended · 3 open.
  val ended = endedThree(reply(*three))
  // L3, many: twelve items, 360 wide, and four ended.
  val manyLive = listOf("cmd" to "npm run dev -- --port 5173" to 41 * MIN, "cmd" to "npm run storybook -- -p 6006" to 40 * MIN, "ag" to Board.AGENT to 22 * MIN,
                        "cmd" to "./gradlew :plugins:j3:test --continue" to 18 * MIN, "cmd" to "docker compose up db cache" to 17 * MIN, "ag" to "Audit the README links" to 15 * MIN,
                        "cmd" to "tail -f build/logs/ide.log" to 12 * MIN, "cmd" to "cargo watch -x 'test -p j3-core'" to 9 * MIN, "ag" to "Find the slow tests" to 7 * MIN,
                        "cmd" to "pnpm -r --parallel lint --fix" to 5 * MIN, "cmd" to "python3 -m http.server 8000" to 3 * MIN, "cmd" to "go test ./... -run TestCart -count=1" to 41 * sec)
    .mapIndexed { i, (kw, ago) -> if (kw.first == "ag") agent("m$i", kw.second, ago) else cmd("m$i", kw.second, ago) }
  val manyEnded = (0 until 4).map { cmd("e$it", "make lint-$it", 50 * MIN) }
  val many = reply(*(manyLive + manyEnded).toTypedArray(), endedAgo = 41 * MIN)
    .with(*manyEnded.mapIndexed { i, e -> LiveSignal.RecordEnded(e.key, owner, LiveState.ENDED, 0, now - 45 * MIN + i * sec) }.toTypedArray())
  // L4, one item each: Stopping… while the agent is asked; after 5 s, with its notice; Stopped by SIGTERM; outlived SIGKILL.
  val watch = { cmd("wa", Board.WATCH, 57 * MIN + 22 * sec) }
  val l4Stopping = reply(watch()).with(LiveSignal.StopAsked("wa", owner, StopAttempt(1, StopStep.ASKED), now - 2 * sec))
  val l4Term = reply(watch()).with(LiveSignal.StopAsked("wa", owner, StopAttempt(1, StopStep.ASKED), now - 6 * sec), LiveSignal.StopStepDone("wa", owner, 1, StopStep.TERM, now - 1 * sec))
  val l4Stopped = reply(cmd("wa", Board.WATCH, 57 * MIN + 29 * sec)).with(LiveSignal.StopAsked("wa", owner, StopAttempt(1, StopStep.ASKED), now - 7 * sec), LiveSignal.StopStepDone("wa", owner, 1, StopStep.TERM, now - 2 * sec),
                                      LiveSignal.ProcessGone("wa", owner, ProcIdentity(48211, Instant.EPOCH), now, 0, 1))
  val l4Outlived = reply(cmd("wa", Board.WATCH, 58 * MIN + 1 * sec)).with(
    LiveSignal.StopAsked("wa", owner, StopAttempt(1, StopStep.ASKED), now - 9 * sec), LiveSignal.StopStepDone("wa", owner, 1, StopStep.KILL, now - 1 * sec),
    LiveSignal.StopFailed("wa", owner, 1, StopFailure.OUTLIVED, now, pid = 48211))

  // L5: the dev server and the subagent live; pytest ended 1m ago, after the reply.
  val l5 = reply(cmd("dev", Board.DEV, 14 * MIN + 2 * sec), agent("ag", Board.AGENT, 6 * MIN + 11 * sec), cmd("py", Board.PYTEST, 2 * MIN + 12 * sec))
    .with(LiveSignal.RecordEnded("py", owner, LiveState.ENDED, 0, now - 1 * MIN))
  // The transcript's rows of L5: pytest's still reads running there; the live work no longer follows it.
  val l5Rows = l5.entries.map { e ->
    j3.ui.chat.BackgroundRow(e.taskId, e.label, e.startedAt, j3.threads.BackgroundState.RUNNING, null, null, "", "s-1",
      if (e.kind == j3.sessions.LiveKind.SUBAGENT) j3.threads.BackgroundKind.SUBAGENT else j3.threads.BackgroundKind.COMMAND, e.toolKey)
  }
  fun facts(state: LiveWorkState, head: ActivityHeader, opened: Boolean = false, turnRuns: Boolean = false) = DetailsFacts(
    title = "Release 0.1.7", threadId = "lw", activity = head, started = true, lastSaid = "Released 0.1.7 to the beta channel.",
    live = liveGroups(state, turnRuns, false, true, opened, now),
  )
  val working = ActivityHeader("Working in background", DotState.Working, "Turn 39")
  val turn = ActivityHeader("Working", DotState.Working, "Turn 39 · 1m")
  val done = ActivityHeader("Done", DotState.Idle, "Turn 39", "Released 0.1.7 to the beta channel.")
  fun act(open: Set<String>, groups: Map<LiveGroup, Boolean> = emptyMap()) = DetailsActions(live = LiveActions(
    groupFolded = { groups[it] ?: (it != LiveGroup.Background) }, itemOpen = { it in open },
    output = { item -> when (item.key) {
      "dev" -> OutputView(Board.DEV_OUT, 1204)
      "gr" -> OutputView(Board.GR_OUT, 388)
      "py" -> OutputView(listOf("....................", "48 passed in 71.2s"), 0)
      "wa" -> OutputView(listOf("rebuilt 14 assets in 212 ms", "watching build/assets", if (item.entry.state == LiveState.STOPPED && item.entry.exit == 137) "[killed]" else "Terminated: 15"), 0)
      else -> null
    } },
    steps = { StepsView(Board.AG_STEPS, 9) },
  ))
  val endedOpen = mapOf(LiveGroup.Ended to false)
  val frames = listOf(
    Triple("l2-during", 380, facts(during, turn, turnRuns = true) to act(emptySet())),
    Triple("l2", 380, facts(l2, working) to act(emptySet())),
    Triple("l3", 440, facts(l3, working) to act(setOf("dev", "ag"))),
    Triple("l3-ended", 440, facts(ended, done, opened = true) to act(setOf("wa"), endedOpen)),
    Triple("l3-many", 360, facts(many, working) to act(emptySet())),
    Triple("l4-stopping", 420, facts(l4Stopping, working) to act(emptySet())),
    Triple("l4-term", 420, facts(l4Term, working) to act(emptySet())),
    Triple("l4-stopped", 420, facts(l4Stopped, done, opened = true) to act(setOf("wa"), endedOpen)),
    Triple("l4-outlived", 420, facts(l4Outlived, working) to act(emptySet())),
    // L5: one moment, four views. Details Now; then the group as Running now's Details opens it.
    Triple("l5-now", 328, facts(l5, working) to act(emptySet())),
    Triple("l5-window", 328, facts(l5, working, opened = true) to act(setOf("dev", "py"), endedOpen)),
  )
  // L1, the thread list: a turn runs; the reply ended with 2 items live; the last ended; 232 wide.
  val clock = System.currentTimeMillis()
  fun thread(id: String, title: String, project: String, agent: String) =
    j3.threads.J3Thread(id, title, project, agent, null, j3.threads.ThreadState.IDLE, "s-$id", 0, 0)
  val other = thread("img", "Audit image sizes on product pages", "/dev/null/shop", "gemini")
    .copy(state = j3.threads.ThreadState.WORKING, turnStartedAt = clock - 2 * MIN)
  val old = thread("flk", "Fix the flaky cart test", "/dev/null/shop", "codex")
    .copy(outcome = j3.threads.TurnOutcome.DONE, finishedAt = clock - 60 * MIN, readAt = clock, lastSaid = "The test waits for the totals now.")
  val release = thread("rel", "Release 0.1.7", "/dev/null/j3", "claude")
  val turnRuns = release.copy(state = j3.threads.ThreadState.WORKING, turnStartedAt = clock - 14 * MIN)
  val kid = j3.threads.SubagentInfo("bg-t39-agent", Board.AGENT, startedAt = clock - 6 * MIN)
  val behind = release.copy(outcome = j3.threads.TurnOutcome.DONE, finishedAt = clock - 3 * MIN, readAt = clock,
    lastSaid = "Released 0.1.7 to the beta channel.", subagents = listOf(kid), live = j3.threads.LiveCounts(1, 1, clock - 22 * MIN))
  val doneNow = behind.copy(live = j3.threads.LiveCounts(), subagents = emptyList(), finishedAt = clock, readAt = 0)
  val doing = mapOf("rel" to j3.ui.ThreadNow.Running("./gradlew buildPlugin", clock - 60_000))
  fun list(vararg threads: j3.threads.J3Thread) = j3.ui.threadsPanelState(threads.toList(), clock, doing = doing)
  val lists = listOf(
    Triple("l1-turn", 320, list(turnRuns, other, old)), Triple("l1-behind", 320, list(behind, other, old)),
    Triple("l1-done", 320, list(doneNow, other, old)), Triple("l1-narrow", 232, list(behind, other)),
    // L5's thread row: the same moment, 300 wide.
    Triple("l5-row", 300, list(behind, other)),
  )
  val laf = com.intellij.ide.ui.LafManager.getInstance()
  val before = withContext(Dispatchers.EDT) { laf.currentUIThemeLookAndFeel }
  val pictures = ArrayList<String>()
  try {
    for ((theme, name) in listOf(j3.ui.J3_LIGHT to "light", j3.ui.J3_DARK to "dark")) {
      withContext(Dispatchers.EDT) { laf.installedThemes.firstOrNull { it.id == theme }?.let { laf.setCurrentLookAndFeel(it, false); laf.updateUI() } }
      delay(3500)
      for ((frame, width, state) in lists) {
        val image = withContext(Dispatchers.EDT) { StatesSheet.compose(width, 900, whole = true) { DevList(state, width) } }
        val saved = "dev-frame-livework-$frame-$name.png"
        withContext(Dispatchers.IO) { ImageIO.write(image, "png", J3Paths.home().resolve(saved).toFile()) }
        pictures += saved
      }
      // L5's Running now: the background line of the dev server and the subagent, as the chat draws it.
      run {
        val image = withContext(Dispatchers.EDT) {
          StatesSheet.compose(356, 300, whole = true) {
            // As the chat makes it: the transcript's rows that the live work follows (pytest ended: not counted).
            val running = j3.ui.chat.backgroundRunning(l5Rows, j3.ui.chat.liveFollowed(l5))
            val agents = running.count { it.kind == j3.threads.BackgroundKind.SUBAGENT }
            j3.ui.chat.RunningPanel(emptyList(), running.size, {}) {
              j3.ui.chat.backgroundLine(running, "Background", " · ")?.let { line ->
                j3.ui.chat.BackgroundLineRow(line, j3.ui.chat.stopLook(false, false, stopping = false), j3.ui.chat.stopName(running.size - agents, agents), {}, {})
              }
            }
          }
        }
        val saved = "dev-frame-livework-l5-running-$name.png"
        withContext(Dispatchers.IO) { ImageIO.write(image, "png", J3Paths.home().resolve(saved).toFile()) }
        pictures += saved
      }
      for ((frame, width, made) in frames) {
        val (f, a) = made
        val image: BufferedImage = withContext(Dispatchers.EDT) {
          StatesSheet.compose(width, 900, whole = true) { j3.ui.details.DetailsView(f, emptySet(), a) }
        }
        val framed = BufferedImage(image.width + 48, image.height + 48, BufferedImage.TYPE_INT_RGB)
        val g = framed.createGraphics()
        g.color = swingColor(KitColor.SurfaceFrame, name == "dark")
        g.fillRect(0, 0, framed.width, framed.height)
        g.drawImage(image, 24, 24, null)
        g.dispose()
        val saved = "dev-frame-livework-$frame-$name.png"
        withContext(Dispatchers.IO) { ImageIO.write(framed, "png", J3Paths.home().resolve(saved).toFile()) }
        pictures += saved
      }
    }
  }
  finally {
    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.EDT) { if (before != null) { laf.setCurrentLookAndFeel(before, false); laf.updateUI() } }
  }
  return "pictures=${pictures.size} $pictures"
}
