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
                       "12:04:31 [vite] page reload src/App.tsx", "12:04:33 [vite] hmr update /src/App.tsx")
  val GR_OUT = listOf("> Task :plugins:j3:compileTestKotlin", "> Task :plugins:j3:test", "BackgroundLineTest > counts subagents PASSED",
                      "BackgroundLineTest > words of a stopped line PASSED", "ChatViewModelTest > stop sends one message PASSED", "RunningPanelTest > folds PASSED")
  val AG_STEPS = listOf(StepView(false, "Read CHANGELOG.md", "1s"), StepView(false, "git tag --list 'v0.1.*'", "0.4s"), StepView(true, "Compare 0.1.6 and 0.1.7", "2m 10s"))
}

private const val MIN = 60_000L

/**
 * `live-work-shots` (#79 Tasks 12 and 15): the frames of board #79 L2, L3 and L4 drawn by Details from made-up live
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

  // L2, after the reply: the dev server, the subagent and the tests, which are stopping; pytest ended.
  val l2 = reply(cmd("dev", Board.DEV, 14 * MIN + 2_000), agent("ag", Board.AGENT, 6 * MIN + 11_000), cmd("gr", Board.GRADLE, 3 * MIN + 10_000), cmd("py", Board.PYTEST, 2 * MIN))
    .with(LiveSignal.RecordEnded("py", owner, LiveState.ENDED, 0, now - 2 * MIN + 72_000), LiveSignal.StopAsked("gr", owner, StopAttempt(1, StopStep.ASKED), now - 2_000))
  // L3, 440 wide: two folds open; three ended, folded.
  val l3 = reply(cmd("dev", Board.DEV, 14 * MIN + 2_000), agent("ag", Board.AGENT, 6 * MIN + 11_000), cmd("gr", Board.GRADLE, 3 * MIN + 10_000),
                 cmd("wa", Board.WATCH, 58 * MIN), cmd("ca", Board.CARGO, 5 * MIN), cmd("py", Board.PYTEST, 4 * MIN))
    .with(LiveSignal.ToolStopped("wa", owner, now - 58 * MIN + 57 * MIN + 22_000 - 60_000),
          LiveSignal.RecordEnded("ca", owner, LiveState.FAILED, 101, now - 5 * MIN + 2 * MIN + 3_000),
          LiveSignal.RecordEnded("py", owner, LiveState.ENDED, 0, now - 4 * MIN + 72_000))
  // L3, nothing runs any more: Background · 0, Ended · 3 open.
  val ended = l3.with(LiveSignal.RecordEnded("dev", owner, LiveState.ENDED, 0, now - 30_000), LiveSignal.RecordEnded("ag", owner, LiveState.ENDED, null, now - 20_000),
                      LiveSignal.RecordEnded("gr", owner, LiveState.ENDED, 0, now - 10_000))
  // L3, many: twelve items, 360 wide.
  val many = listOf("cmd" to "npm run dev -- --port 5173" to 41, "cmd" to "npm run storybook -- -p 6006" to 40, "ag" to Board.AGENT to 22,
                    "cmd" to "./gradlew :plugins:j3:test --continue" to 18, "cmd" to "docker compose up db cache" to 17, "ag" to "Audit the README links" to 15,
                    "cmd" to "tail -f build/logs/ide.log" to 12, "cmd" to "cargo watch -x 'test -p j3-core'" to 9, "ag" to "Find the slow tests" to 7,
                    "cmd" to "pnpm -r --parallel lint --fix" to 5, "cmd" to "python3 -m http.server 8000" to 3, "cmd" to "go test ./... -run TestCart -count=1" to 1)
    .mapIndexed { i, (kw, m) -> if (kw.first == "ag") agent("m$i", kw.second, m * MIN) else cmd("m$i", kw.second, m * MIN) }
    .let { reply(*it.toTypedArray(), endedAgo = 41 * MIN) }
  // L4: Stopping… after 5 s with the notice; Stopped by SIGTERM; a process that outlived SIGKILL.
  val l4 = reply(cmd("w1", Board.WATCH, 57 * MIN + 22_000), cmd("w2", Board.WATCH, 57 * MIN + 22_000), cmd("w3", Board.WATCH, 57 * MIN + 29_000), cmd("w4", Board.WATCH, 58 * MIN + 1_000))
    .with(LiveSignal.StopAsked("w2", owner, StopAttempt(1, StopStep.ASKED), now - 6_000), LiveSignal.StopStepDone("w2", owner, 1, StopStep.TERM, now - 1_000),
          LiveSignal.StopAsked("w3", owner, StopAttempt(2, StopStep.ASKED), now - 9_000), LiveSignal.StopStepDone("w3", owner, 2, StopStep.TERM, now - 4_000),
          LiveSignal.ProcessGone("w3", owner, ProcIdentity(48211, Instant.EPOCH), now, 0, 1),
          LiveSignal.StopAsked("w4", owner, StopAttempt(3, StopStep.ASKED), now - 9_000), LiveSignal.StopStepDone("w4", owner, 3, StopStep.KILL, now - 1_000),
          LiveSignal.StopFailed("w4", owner, 3, StopFailure.OUTLIVED, now, pid = 48211))

  fun facts(state: LiveWorkState, head: ActivityHeader, opened: Boolean = false) =
    DetailsFacts(title = "Release 0.1.7", threadId = "lw", activity = head, started = true, live = liveGroups(state, false, false, true, opened, now))
  val working = ActivityHeader("Working in background", DotState.Working, "Turn 39", "Released 0.1.7 to the beta channel.")
  val done = ActivityHeader("Done", DotState.Idle, "Turn 39", "Released 0.1.7 to the beta channel.")
  fun act(open: Set<String>, groups: Map<LiveGroup, Boolean> = emptyMap()) = DetailsActions(live = LiveActions(
    groupFolded = { groups[it] ?: (it != LiveGroup.Background) }, itemOpen = { it in open },
    output = { item -> when (item.key) { "dev" -> OutputView(Board.DEV_OUT, 1204); "gr" -> OutputView(Board.GR_OUT, 388)
                                         "wa" -> OutputView(listOf("rebuilt 14 assets in 212 ms", "watching build/assets", "[killed]"), 0); else -> null } },
    steps = { StepsView(Board.AG_STEPS, 9) },
  ))
  val frames = listOf(
    Triple("l2", 380, facts(l2, working) to act(emptySet())),
    Triple("l3", 440, facts(l3, working) to act(setOf("dev", "ag"))),
    Triple("l3-ended", 440, facts(ended, done, opened = true) to act(setOf("wa"), mapOf(LiveGroup.Ended to false))),
    Triple("l3-many", 360, facts(many, working) to act(emptySet())),
    Triple("l4", 420, facts(l4, working) to act(setOf("w3"), mapOf(LiveGroup.Ended to false))),
  )
  val laf = com.intellij.ide.ui.LafManager.getInstance()
  val before = withContext(Dispatchers.EDT) { laf.currentUIThemeLookAndFeel }
  val pictures = ArrayList<String>()
  try {
    for ((theme, name) in listOf(j3.ui.J3_LIGHT to "light", j3.ui.J3_DARK to "dark")) {
      withContext(Dispatchers.EDT) { laf.installedThemes.firstOrNull { it.id == theme }?.let { laf.setCurrentLookAndFeel(it, false); laf.updateUI() } }
      delay(3500)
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
