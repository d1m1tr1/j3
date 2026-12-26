package j3.ui.kit

import androidx.compose.ui.graphics.drawscope.DrawScope

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import j3.ui.chat.LineIcon

/** The three weights of a text button (bundle.css `.j3-btn`): outlined, the one accent fill of a view, and a toolbar's. */
enum class ButtonKind { Default, Primary, Ghost }

/** The colours of a part in one state: its [ground], its 1 px [edge] (null: none), its [ink]; [strong] words are 600. */
data class PartLook(val ground: Color, val edge: Color?, val ink: Color, val strong: Boolean = false)

/** The run glyph of a button that runs something: a play triangle 7 wide and 9 high, in `success`. */
const val PLAY_W = 7
const val PLAY_H = 9

/**
 * The look of a text button of [kind] (bundle.css, Kit.png): default has a `borderStrong` edge and `surfaceControl`
 * under the pointer or pressed; primary is the `accent` fill with `inkOnAccent` 600 words, darker under the pointer
 * (`accentHover`, the lead's ruling); ghost has no edge, `inkMuted` words, `ink` on `surfaceControl` under the
 * pointer. Any button that is not [enabled], the primary one too, is `inkSubtle` on a `border` edge (ghost: no edge)
 * and has no hover. In High Contrast the pointer draws an outline in place of a ground.
 */
fun buttonLook(kind: ButtonKind, hovered: Boolean, pressed: Boolean, enabled: Boolean, colors: KitColors): PartLook {
  if (!enabled) return PartLook(Color.Transparent, if (kind == ButtonKind.Ghost) null else colors.border, colors.inkSubtle)
  val active = hovered || pressed
  val outline = colors.hoverOutline
  return when (kind) {
    ButtonKind.Primary -> {
      val ground = if (active) colors.accentHover else colors.accent
      PartLook(ground, ground, colors.inkOnAccent, strong = true)
    }
    ButtonKind.Default -> when {
      active && outline != null -> PartLook(Color.Transparent, outline, colors.ink)
      active -> PartLook(colors.surfaceControl, colors.borderStrong, colors.ink)
      else -> PartLook(Color.Transparent, colors.borderStrong, colors.ink)
    }
    ButtonKind.Ghost -> when {
      active && outline != null -> PartLook(Color.Transparent, outline, colors.ink)
      active -> PartLook(colors.surfaceControl, null, colors.ink)
      else -> PartLook(Color.Transparent, null, colors.inkMuted)
    }
  }
}

/** A part's ground and edge in its [shape]. */
fun Modifier.partFrame(look: PartLook, shape: androidx.compose.ui.graphics.Shape): Modifier {
  val grounded = clip(shape).background(look.ground, shape)
  return if (look.edge != null) grounded.border(1.dp, look.edge, shape) else grounded
}

/**
 * A text button: [label] in `body` (primary 600), `controlH` high, padding 0 × `s3`, corner `radius-control`, focus
 * ring 1 out. [run] puts the play glyph before the word. Enter and Space act on key up. [default] makes it the button
 * that Enter anywhere in its dialog presses ([LocalKitDialog], [kitDialogEnter]; no dialog of j3 uses it yet).
 */
@Composable
fun KitButton(
  label: String, onClick: () -> Unit, modifier: Modifier = Modifier, kind: ButtonKind = ButtonKind.Default, run: Boolean = false,
  enabled: Boolean = true, default: Boolean = false, state: RowShownState = rememberRowShown(), said: String = label,
  wrapLabel: Boolean = false, chevron: Boolean = false,
) {
  // The default button of a dialog: Enter in the dialog presses it ([kitDialogEnter]).
  val dialog = LocalKitDialog.current
  val press by androidx.compose.runtime.rememberUpdatedState(onClick)
  androidx.compose.runtime.DisposableEffect(dialog, default, enabled) {
    val action = { press() }
    if (default && enabled && dialog != null) dialog.defaultAction = action
    onDispose { if (dialog?.defaultAction === action) dialog.defaultAction = null }
  }
  val colors = Kit.colors
  val shown = state.partShown()
  val look = buttonLook(kind, shown.hovered, shown.pressed, enabled, colors)
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val style = (if (look.strong) Kit.type.bodyStrong else Kit.type.body).copy(color = look.ink)
  Row(
    modifier
      .heightIn(min = Kit.size.controlH.dp, max = if (wrapLabel) androidx.compose.ui.unit.Dp.Infinity else Kit.size.controlH.dp)
      .kitFocusRing(shown.ring, shape, FOCUS_OFFSET_BUTTON)
      .partFrame(look, shape)
      .kitPress(state, said, Role.Button, enabled, onClick)
      .padding(horizontal = KitSpace.dp.s3),
    horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1_5), verticalAlignment = Alignment.CenterVertically,
  ) {
    if (run) PlayGlyph(runGlyphColor(kind, enabled, colors))
    // Approval choices can differ only in their last words.
    if (wrapLabel) BasicText(label, Modifier.padding(vertical = KitSpace.dp.s1), style = style)
    else BasicText(label, style = style, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    if (chevron) FoldChevron(open = true, color = colors.inkMuted)
  }
}

/** A dialog of the kit: the action its default button gives Enter. */
class KitDialog {
  var defaultAction: (() -> Unit)? = null
}

/** The dialog a button stands in, or null outside one. */
val LocalKitDialog = androidx.compose.runtime.staticCompositionLocalOf<KitDialog?> { null }

/** The root of a kit dialog: Enter (on key up) that no part inside took presses the default button of [dialog]. */
fun Modifier.kitDialogEnter(dialog: KitDialog): Modifier = onKeyEvent { event ->
  val enter = event.key == androidx.compose.ui.input.key.Key.Enter || event.key == androidx.compose.ui.input.key.Key.NumPadEnter
  if (enter && event.type == androidx.compose.ui.input.key.KeyEventType.KeyUp) dialog.defaultAction?.let { it(); true } ?: false else false
}

/** The run glyph's colour: `success`, but `inkOnAccent` on a primary button (green on the accent is under 3 to 1), `inkSubtle` disabled. */
fun runGlyphColor(kind: ButtonKind, enabled: Boolean, colors: KitColors): Color = when {
  !enabled -> colors.inkSubtle
  kind == ButtonKind.Primary -> colors.inkOnAccent
  else -> colors.success
}

/** The play glyph of a run button: a triangle [PLAY_W] × [PLAY_H] pointing right. */
@Composable
fun PlayGlyph(color: Color) {
  Canvas(Modifier.size(PLAY_W.dp, PLAY_H.dp)) {
    val path = Path().apply {
      moveTo(0f, 0f)
      lineTo(size.width, size.height / 2)
      lineTo(0f, size.height)
      close()
    }
    drawPath(path, color)
  }
}

/** What a round button does: send a message, or stop the turn. */
enum class RoundKind { Send, Queue, Stop }

/** The stop square of a round button, and its corner. */
const val STOP_SQUARE = 10
const val STOP_CORNER = 2

/** The send arrow's stroke. */
private const val ARROW_STROKE = 1.6f

/**
 * The look of a round button (bundle.css `.j3-iconbtn`): an `ink` disc with its glyph in `surfaceFrame`. Disabled,
 * the disc is `borderStrong` and the glyph `surfaceIsland`: 1.6 to 1 light, 2.1 to 1 dark. An accepted low pair by
 * the lead's ruling: a disabled part has no floor (WCAG 1.4.11), and the user's system draws it so. It is not in
 * [j3.ui.KNOWN_LOW_CONTRAST], which holds words.
 */
fun roundLook(enabled: Boolean, colors: KitColors): PartLook =
  if (enabled) PartLook(colors.ink, null, colors.surfaceFrame) else PartLook(colors.borderStrong, null, colors.surfaceIsland)

/** The round send, queue or stop button of the composer: a `controlH` disc, said as [said]. */
@Composable
fun RoundButton(kind: RoundKind, said: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, state: RowShownState = rememberRowShown()) {
  val colors = Kit.colors
  val shown = state.partShown()
  val look = roundLook(enabled, colors)
  val disc = Kit.size.controlH
  Box(
    modifier.size(disc.dp).kitFocusRing(shown.ring, CircleShape, FOCUS_OFFSET_BUTTON).partFrame(look, CircleShape)
      .kitPress(state, said, Role.Button, enabled, onClick),
    contentAlignment = Alignment.Center,
  ) {
    when (kind) {
      RoundKind.Stop -> Canvas(Modifier.size(STOP_SQUARE.dp)) {
        drawRoundRect(look.ink, size = Size(size.width, size.height), cornerRadius = CornerRadius(STOP_CORNER.dp.toPx()))
      }
      RoundKind.Send, RoundKind.Queue -> Canvas(Modifier.size(Kit.size.icon.dp)) {
        val w = size.width
        val stroke = ARROW_STROKE.dp.toPx()
        val queue = kind == RoundKind.Queue
        val top = w * (if (queue) 0.38f else 0.2f)
        if (queue) drawLine(look.ink, Offset(w * 0.2f, w * 0.12f), Offset(w * 0.8f, w * 0.12f), stroke, StrokeCap.Round)
        val head = Offset(w / 2, top)
        drawLine(look.ink, Offset(w / 2, w * 0.8f), head, stroke, StrokeCap.Round)
        drawLine(look.ink, head, Offset(w * 0.25f, top + w * 0.25f), stroke, StrokeCap.Round)
        drawLine(look.ink, head, Offset(w * 0.75f, top + w * 0.25f), stroke, StrokeCap.Round)
      }
    }
  }
}

/** The two sizes of an icon button: in island headers, and in rows. */
enum class IconButtonSize(val px: Int) { Header(24), Row(20) }

/**
 * The look of an icon button: a 16 icon in `inkMuted`; under the pointer `ink` on `surfaceControl` (High Contrast:
 * an outline); on a row whose own ground is `surfaceControl` under the pointer ([onHoverGround]) `ink` on `border`, so
 * the button stands out from the row (Kit.png frame 3); on a selected row ([onSelection]) `ink`; disabled `inkSubtle`.
 */
fun iconButtonLook(hovered: Boolean, pressed: Boolean, enabled: Boolean, onSelection: Boolean, colors: KitColors, onHoverGround: Boolean = false, danger: Boolean = false): PartLook {
  if (!enabled) return PartLook(Color.Transparent, null, colors.inkSubtle)
  val active = hovered || pressed
  // A danger button (a row's Stop) turns `danger` under the pointer, on the ground it would have.
  val activeInk = if (danger) colors.danger else colors.ink
  return when {
    active && colors.hoverOutline != null -> PartLook(Color.Transparent, colors.hoverOutline, activeInk)
    active && onHoverGround -> PartLook(colors.border, null, activeInk)
    active -> PartLook(colors.surfaceControl, null, activeInk)
    onSelection -> PartLook(Color.Transparent, null, colors.ink)
    else -> PartLook(Color.Transparent, null, colors.inkMuted)
  }
}

/**
 * An icon button: the 16 [icon] (paths of a line icon) in a [size] square, corner `radius-control`. It always has a
 * tooltip ([tip], which it also says), drawn by the kit's tooltip. [onHoverGround]: it stands on a row that is under
 * the pointer, whose ground is `surfaceControl` ([iconButtonLook]).
 */
@Composable
fun IconButton(
  icon: List<String>, tip: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: IconButtonSize = IconButtonSize.Header,
  enabled: Boolean = true, onSelection: Boolean = false, state: RowShownState = rememberRowShown(), onHoverGround: Boolean = false,
  said: String = tip, focusableWhenDisabled: Boolean = false, danger: Boolean = false, tipOnFocus: Boolean = focusableWhenDisabled,
) {
  IconButtonFrame(tip, onClick, modifier, size, enabled, onSelection, state, onHoverGround, said, focusableWhenDisabled, danger, tipOnFocus) { ink ->
    LineIcon(icon, ink, size = Kit.size.icon.toFloat())
  }
}

/**
 * An icon button that draws a filled [glyph] (a row's Stop, [rowStopGlyph]) in its ink, 16 square; otherwise as the
 * icon button of a line icon. [said] is its name for a screen reader (`Stop: npm run dev`), apart from the [tip];
 * [focusableWhenDisabled] keeps its Tab stop while it is off, so its tooltip can say why; [tipOnFocus] shows the
 * tooltip while it has keyboard focus too, and over it, not under the pointer; [danger] turns it `danger` under the pointer (#79, from #74 Task 10).
 */
@Composable
fun IconButton(
  glyph: DrawScope.(Color) -> Unit, tip: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: IconButtonSize = IconButtonSize.Header,
  enabled: Boolean = true, onSelection: Boolean = false, state: RowShownState = rememberRowShown(), onHoverGround: Boolean = false,
  said: String = tip, focusableWhenDisabled: Boolean = false, danger: Boolean = false, tipOnFocus: Boolean = focusableWhenDisabled,
) {
  IconButtonFrame(tip, onClick, modifier, size, enabled, onSelection, state, onHoverGround, said, focusableWhenDisabled, danger, tipOnFocus) { ink ->
    androidx.compose.foundation.Canvas(Modifier.size(Kit.size.icon.dp)) { glyph(ink) }
  }
}

/** The frame, the behaviour and the tooltips of an icon button; [content] draws its icon in the ink it is given. */
@Composable
private fun IconButtonFrame(
  tip: String, onClick: () -> Unit, modifier: Modifier, size: IconButtonSize, enabled: Boolean, onSelection: Boolean, state: RowShownState,
  onHoverGround: Boolean, said: String, focusableWhenDisabled: Boolean, danger: Boolean, tipOnFocus: Boolean, content: @Composable (Color) -> Unit,
) {
  val colors = Kit.colors
  val shown = state.partShown()
  val look = iconButtonLook(shown.hovered, shown.pressed, enabled, onSelection, colors, onHoverGround, danger)
  val shape = RoundedCornerShape(KitRadius.dp.control)
  // A button that is off says why with its name: the reason is its tooltip.
  val name = if (!enabled && focusableWhenDisabled && said != tip) "$said, $tip" else said
  // The tooltip of the pointer stays quiet while the keyboard's shows: one tooltip at a time.
  KitTooltip(tip, enabled = !(tipOnFocus && shown.ring), above = tipOnFocus) {
    Box(
      modifier.size(size.px.dp).kitFocusRing(shown.ring, shape, FOCUS_OFFSET_BUTTON).partFrame(look, shape)
        .kitPress(state, name, Role.Button, enabled, onClick, focusableWhenDisabled = focusableWhenDisabled),
      contentAlignment = Alignment.Center,
    ) {
      content(look.ink)
      // With the keyboard on it, the tooltip shows over the button: a pointer is not needed to read it. Opt-in: a
      // popup of its own is another window, which a button of a row of today does not open.
      if (tipOnFocus && shown.ring) {
        // As the board draws it (M6 `.tip`): above the button, its right edge 4 past the button's.
        val gap = with(androidx.compose.ui.platform.LocalDensity.current) { KitSpace.s1_5.dp.roundToPx() }
        val past = with(androidx.compose.ui.platform.LocalDensity.current) { KitSpace.s1.dp.roundToPx() }
        androidx.compose.ui.window.Popup(popupPositionProvider = androidx.compose.runtime.remember(gap, past) { aboveRight(gap, past) }) { KitTooltipBody(tip) }
      }
    }
  }
}

/** Places a popup above its anchor, [gap] over it, its right edge [past] beyond the anchor's right edge. */
internal fun aboveRight(gap: Int, past: Int) = object : androidx.compose.ui.window.PopupPositionProvider {
  override fun calculatePosition(
    anchorBounds: androidx.compose.ui.unit.IntRect, windowSize: androidx.compose.ui.unit.IntSize, layoutDirection: androidx.compose.ui.unit.LayoutDirection,
    popupContentSize: androidx.compose.ui.unit.IntSize,
  ) = androidx.compose.ui.unit.IntOffset(anchorBounds.right + past - popupContentSize.width, anchorBounds.top - gap - popupContentSize.height)
}

/** The chevron of a menu trigger. */
const val TRIGGER_CHEVRON = 12

/**
 * The look of a menu trigger: ghost words in `ink` and a chevron; `surfaceControl` under the pointer, `selection`
 * while its menu is [open]; disabled `inkSubtle`.
 */
fun menuTriggerLook(hovered: Boolean, open: Boolean, enabled: Boolean, colors: KitColors): PartLook = when {
  !enabled -> PartLook(Color.Transparent, null, colors.inkSubtle)
  open -> PartLook(colors.selection, null, colors.ink)
  hovered && colors.hoverOutline != null -> PartLook(Color.Transparent, colors.hoverOutline, colors.ink)
  hovered -> PartLook(colors.surfaceControl, null, colors.ink)
  else -> PartLook(Color.Transparent, null, colors.ink)
}

/** A menu trigger: [label] and a 12 chevron, down, up while the menu is [open]. Said as [said] (the label), a button. */
@Composable
fun MenuTrigger(
  label: String, open: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, said: String = label,
  state: RowShownState = rememberRowShown(),
) {
  val colors = Kit.colors
  val shown = state.partShown()
  val look = menuTriggerLook(shown.hovered || shown.pressed, open, enabled, colors)
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val openMenu by androidx.compose.runtime.rememberUpdatedState(onClick)
  Row(
    modifier.height(Kit.size.controlH.dp).kitFocusRing(shown.ring, shape, FOCUS_OFFSET_BUTTON).partFrame(look, shape)
      // Down opens the menu too, as the platform's menu buttons do.
      .onPreviewKeyEvent { event ->
        if (enabled && !open && event.key == androidx.compose.ui.input.key.Key.DirectionDown && event.type == androidx.compose.ui.input.key.KeyEventType.KeyDown) {
          openMenu()
          true
        }
        else false
      }
      .kitPress(state, said, Role.Button, enabled, onClick).padding(horizontal = KitSpace.dp.s2),
    horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1), verticalAlignment = Alignment.CenterVertically,
  ) {
    BasicText(label, style = Kit.type.body.copy(color = look.ink), maxLines = 1)
    FoldChevron(open = true, color = look.ink, modifier = Modifier.size(TRIGGER_CHEVRON.dp), up = open)
  }
}
