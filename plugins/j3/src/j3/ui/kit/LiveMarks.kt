package j3.ui.kit

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * What live marks move by: the shared ticker [motion], whether the policy lets them move ([allowed]), and the
 * [clock] their start delay counts on (the ticker's own). [startDelayMs] is 0 in a picture of a chosen moment.
 */
class MotionEnv(
  val motion: LiveMotion, val allowed: State<Boolean>, val clock: MotionClock = SystemMotionClock,
  internal val startDelayMs: Int = KitMotion.START_DELAY_MS,
) {
  companion object {
    /** No motion: what a surface with no app gets (tests, pictures without one). Nothing subscribes to its ticker. */
    val Still: MotionEnv = MotionEnv(LiveMotion({ _, _ -> AutoCloseable {} }), mutableStateOf(false))
  }
}

/** The motion of the surface. [ProvideKit] provides the app's when no other is above it. */
val LocalMotion: ProvidableCompositionLocal<MotionEnv> = staticCompositionLocalOf { MotionEnv.Still }

/**
 * Whether the Swing panel that holds this Compose surface is showing. The j3 hosts provide it from the panel
 * (`j3.ui.j3ComposePanel`, `addJ3ComposeTab`): false until the panel is known. Null when no host provided it;
 * [ProvideKit] then provides [Showing].
 */
val LocalPanelShowing: ProvidableCompositionLocal<State<Boolean>?> = staticCompositionLocalOf { null }

/** A panel that is always showing: a surface with no j3 host (tests, pictures). */
internal val Showing: State<Boolean> = mutableStateOf(true)

/**
 * The part of this Compose surface that its Swing host shows, in the surface's px: what the host's parents (a
 * scroll pane, a split) leave of it. Null when no host provides it, or the value is null: the whole surface.
 */
val LocalHostViewport: ProvidableCompositionLocal<State<Rect?>?> = staticCompositionLocalOf { null }

/**
 * A mark's own state of being on screen: placed in the window ([placed]), not cut away by a parent ([unclipped]),
 * and whether it was in the host's viewport when it was last placed ([inView], which only makes the gate look
 * again). [bounds] are its last bounds in the window, kept outside the snapshot: a scroll writes no state unless an
 * answer changes.
 */
private class OnScreen {
  var placed by mutableStateOf(false)
  var unclipped by mutableStateOf(false)
  var inView by mutableStateOf(false)
  var bounds: Rect = Rect.Zero

  /** Whether the last bounds are in [viewport] (null: the whole surface). */
  fun inside(viewport: Rect?): Boolean = bounds.width > 0f && bounds.height > 0f &&
    (viewport == null || viewport.width > 0f && viewport.height > 0f && bounds.overlaps(viewport))

  fun check(viewport: Rect?) {
    val shown = inside(null)
    if (shown != unclipped) unclipped = shown
    val seen = inside(viewport)
    if (seen != inView) inView = seen
  }
}

/** When a mark was first seen live: [liveSinceMs] when known, else the first composition while live. */
private class Start(var since: Long? = null) {
  var started by mutableStateOf(false)
}

/**
 * The gates of one mark. [open] is true while every gate is open: the policy allows motion, the window is focused,
 * the panel is showing, the mark is on screen, it is live and not frozen, and it has been live for
 * [KitMotion.START_DELAY_MS]. [settles] is true while a closed gate is the mark's own (frozen or ended) and the
 * place still moves: then a dot eases back to full instead of snapping. [track] goes on the mark.
 */
internal class MarkGate(val open: Boolean, val settles: Boolean, val track: Modifier)

/**
 * The gates a mark uses to decide to move: open while the policy allows it, its window is focused, its panel and
 * the mark are showing, it is [live] and not [frozen], and it has been live for [KitMotion.START_DELAY_MS] since
 * [liveSinceMs] (else since it was first composed live). [identity] is the live item: a new one waits again.
 * [MarkGate.track] must go on the mark itself.
 */
@Composable
internal fun motionGate(live: Boolean, frozen: Boolean, liveSinceMs: Long?, identity: Any? = null): MarkGate {
  val env = LocalMotion.current
  val runs = motionRuns()
  val screen = remember { OnScreen() }
  val start = remember(identity) { Start() }
  // A mark that stops being live starts again when it is live again.
  start.since = if (live) liveSinceMs ?: start.since ?: env.clock.nowMs() else null
  // The host's viewport is read here: it changes only when the Swing parents move, and then the gate closes in the
  // same frame. A move of the mark itself is checked where it is placed.
  val viewport = LocalHostViewport.current
  @Suppress("UNUSED_EXPRESSION") screen.inView // a move of the mark across the viewport's edge looks again
  val inView = viewport == null || screen.inside(viewport.value)
  // The viewport may have come to the mark, or left it: a later move of the mark is a change from what is true now.
  androidx.compose.runtime.SideEffect { if (screen.inView != inView) screen.inView = inView }
  val place = runs && screen.placed && screen.unclipped && inView
  val eligible = place && live && !frozen
  LaunchedEffect(start, live) {
    if (!live) start.started = false
  }
  LaunchedEffect(start, eligible) {
    val since = start.since
    if (!eligible || start.started || since == null) return@LaunchedEffect
    val wait = env.startDelayMs - (env.clock.nowMs() - since)
    if (wait > 0) delay(wait)
    start.started = true
  }
  val track = remember(screen, viewport) {
    Modifier
      .onVisibilityChanged(minFractionVisible = 0f) { screen.placed = it }
      .onGloballyPositioned { c ->
        screen.bounds = c.boundsInWindow()
        screen.check(viewport?.let { Snapshot.withoutReadObservation { it.value } })
      }
  }
  return MarkGate(open = eligible && start.started, settles = place, track = track)
}

/**
 * Whether a one-shot motion may run here: the policy allows it, the window is focused and the panel is showing
 * (Rulings 3 and 4). When it is false, a scroll or a re-sort stands at its end at once.
 */
@Composable
fun motionRuns(): Boolean =
  LocalMotion.current.allowed.value && LocalWindowInfo.current.isWindowFocused && (LocalPanelShowing.current ?: Showing).value

/** When something that started at [wallMs] of the system's clock began, on the clock of the marks: a mark of it does not wait its start delay again. */
@Composable
internal fun liveSince(wallMs: Long?): Long? {
  val clock = LocalMotion.current.clock
  return remember(wallMs, clock) { wallMs?.let { clock.nowMs() - (System.currentTimeMillis() - it) } }
}

/**
 * Scrolls to [index]. It glides while motion may run ([runs] reads [motionRuns] as a state), and stands there at once
 * where it may not, also when that changes on the way. A scroll of the user ends it, as it ends the list's own.
 */
suspend fun LazyListState.glideToItem(index: Int, runs: () -> Boolean) {
  var stopped = !runs()
  if (!stopped) coroutineScope {
    val glide = launch { animateScrollToItem(index) }
    val watch = launch {
      snapshotFlow(runs).first { !it }
      stopped = true
      glide.cancel()
    }
    glide.join()
    watch.cancel()
    if (glide.isCancelled && !stopped) throw CancellationException("the user scrolled")
  }
  if (stopped) scrollToItem(index)
}

/** Holds the shared ticker while [open]; lets it go when the gate closes or the mark leaves. */
@Composable
internal fun Subscribe(motion: LiveMotion, open: Boolean, does: MarkMotion) {
  DisposableEffect(motion, open) {
    val held = if (open) motion.subscribe(does) else null
    onDispose { held?.close() }
  }
}

/**
 * Turns the content with the shared phase ([spinAngle]) while every gate is open ([motionGate]); else it stands at
 * angle 0, at once (board M1: a frozen ring snaps upright). The phase is read only in the layer, so a tick
 * recomposes nothing.
 */
@Composable
fun Modifier.liveSpin(live: Boolean, frozen: Boolean, liveSinceMs: Long? = null, identity: Any? = null): Modifier {
  val env = LocalMotion.current
  val gate = motionGate(live, frozen, liveSinceMs, identity)
  Subscribe(env.motion, gate.open, MarkMotion.Spin)
  val phase = env.motion.phaseMs
  val open = gate.open
  return this.then(gate.track).graphicsLayer { rotationZ = if (open) spinAngle(phase.value, env.motion.spinSteps) else 0f }
}

/**
 * Dims the content with the shared pulse ([pulseAlpha]) under the same gates as [liveSpin]. A dot that freezes or
 * ends eases back to full in [KitMotion.SETTLE_MS]; when the policy, the window, the panel or the screen stops it,
 * it is full at once.
 */
@Composable
fun Modifier.livePulse(live: Boolean, frozen: Boolean, liveSinceMs: Long? = null, identity: Any? = null): Modifier {
  val env = LocalMotion.current
  val gate = motionGate(live, frozen, liveSinceMs, identity)
  Subscribe(env.motion, gate.open, MarkMotion.Pulse)
  val phase = env.motion.phaseMs
  val open = gate.open
  // A new live item is a new dot: it does not take the last one's opacity or settle.
  val hold = remember(identity) { PulseHold() }
  val progress = remember(identity) { Animatable(1f) }
  // A settle starts from the opacity the layer last drew; the phase is not read here, so a tick does not recompose.
  if (open) hold.wasOpen = true
  else {
    if (hold.wasOpen) hold.from = hold.drawn
    hold.wasOpen = false
    if (!gate.settles) hold.from = 1f
  }
  LaunchedEffect(hold, open, gate.settles) {
    when {
      open -> progress.snapTo(0f)
      gate.settles && hold.from < 1f -> progress.animateTo(1f, tween(KitMotion.SETTLE_MS, easing = settleEasing))
      else -> progress.snapTo(1f)
    }
  }
  return this.then(gate.track).graphicsLayer {
    alpha = (if (open) pulseShown(phase.value) else hold.from + (1f - hold.from) * progress.value).also { hold.drawn = it }
  }
}

/** Where a pulsing dot's settle starts: the opacity it last drew ([drawn]) when its gate closed ([from]). */
private class PulseHold(var from: Float = 1f, var wasOpen: Boolean = false, var drawn: Float = 1f)
