package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

/*
 * The one Copy button of j3 (board `CopyButton`): an icon beside the word so it reads as a button; under the pointer
 * filled and bright with a hand; after a click `✓ Copied` in green for 1.5 s; with the keyboard a thin ring, and
 * Enter or Space copies. Every Copy in j3 is this button.
 */

const val COPY_TIP: String = "Copy to clipboard"
const val COPIED_MS: Long = 1_500

enum class CopyIcon { COPY, TICK }
enum class CopyTone { REST, HOVER, COPIED }

/** What the button shows: its [label], its icon, its tone, and the focus [ring]. */
data class CopyLook(val label: String, val icon: CopyIcon, val tone: CopyTone, val ring: Boolean)

/** The button's look at [now]: copied for [COPIED_MS] after a copy at [copiedAt]; else under the pointer or at rest; the ring with the keyboard on it. */
fun copyLook(hovered: Boolean, focused: Boolean, copiedAt: Long?, now: Long, label: String = "Copy"): CopyLook {
  val copied = copiedAt != null && now >= copiedAt && now - copiedAt < COPIED_MS
  return when {
    copied -> CopyLook("Copied", CopyIcon.TICK, CopyTone.COPIED, ring = focused)
    else -> CopyLook(label, CopyIcon.COPY, if (hovered) CopyTone.HOVER else CopyTone.REST, ring = focused)
  }
}

/**
 * The keys of the button: Enter or Space copies on its press, once however long it is held; it copies again after it
 * is let go. Each key is held on its own; focus that leaves lets them all go ([letGo]).
 */
class CopyKeys {
  private val held = HashSet<String>()

  /** Whether this key event copies: [down] or up, of the activating [key] (`enter`, `space`), null for any other key. */
  fun key(down: Boolean, key: String?): Boolean {
    if (key == null) return false
    if (!down) {
      held.remove(key)
      return false
    }
    return held.add(key)
  }

  fun letGo() = held.clear()
}

/** The name of an activating [key], each its own (Enter, the keypad's Enter, Space); null for any other key. */
fun copyKeyName(key: Key): String? = when (key) {
  Key.Enter -> "enter"
  Key.NumPadEnter -> "numpad-enter"
  Key.Spacebar -> "space"
  else -> null
}

/**
 * The Copy button, named [label]: a press puts [text] (asked at the press) on the clipboard.
 * A second press while it says Copied copies again and starts the 1.5 s anew.
 * With [iconOnly] it is a square of [size] with the icon alone. The tooltip and the name are [label].
 * The tick still shows for a time after a copy.
 */
@Composable
fun CopyButton(text: () -> String, modifier: Modifier = Modifier, label: String = "Copy", iconOnly: Boolean = false, size: androidx.compose.ui.unit.Dp = 28.dp) {
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  val focused by source.collectIsFocusedAsState()
  var copiedAt by remember { mutableStateOf<Long?>(null) }
  var now by remember { mutableStateOf(System.currentTimeMillis()) }
  // Back to Copy once the 1.5 s are over: a press during them starts them again.
  LaunchedEffect(copiedAt) {
    val at = copiedAt ?: return@LaunchedEffect
    now = System.currentTimeMillis()
    delay((at + COPIED_MS - now).coerceAtLeast(0))
    // Back to Copy whatever the clock did meanwhile.
    copiedAt = null
    now = System.currentTimeMillis()
  }
  // The text as it is at the press: a code block that grows is copied whole.
  val current by androidx.compose.runtime.rememberUpdatedState(text)
  val focus = remember { androidx.compose.ui.focus.FocusRequester() }
  fun copy() {
    copyToClipboard(current())
    copiedAt = System.currentTimeMillis()
    now = copiedAt!!
  }
  val forced by CopyButtonDev.forced.collectAsState()
  val look = when (forced) {
    "hover" -> copyLook(hovered = true, focused = false, copiedAt = null, now = 0, label = label)
    "copied" -> copyLook(hovered = false, focused = false, copiedAt = 0, now = 0, label = label)
    "ring" -> copyLook(hovered = false, focused = true, copiedAt = null, now = 0, label = label)
    else -> copyLook(hovered, focused, copiedAt, now, label)
  }
  val colors = JewelTheme.globalColors
  val ink = when (look.tone) {
    CopyTone.REST -> colors.text.info
    CopyTone.HOVER -> colors.text.normal
    CopyTone.COPIED -> j3.ui.shadeColor(j3.ui.J3Palette.green)
  }
  val shape = RoundedCornerShape(5.dp)
  val ring = colors.outlines.focused
  val keys = remember { CopyKeys() }
  Tooltip(tooltip = { Text(if (iconOnly) label else COPY_TIP) }) {
    Row(
      modifier
        .then(if (iconOnly) Modifier.size(size) else Modifier)
        .then(if (look.tone == CopyTone.HOVER) Modifier.background(j3.ui.shadeColor(j3.ui.J3Palette.line), shape) else Modifier)
        // The ring stands 1 px off the button, as the board's outline does, and takes no room: the button does not move.
        .then(if (look.ring) Modifier.drawBehind {
          val off = 1.dp.toPx()
          val width = 1.dp.toPx()
          val out = off + width / 2
          drawRoundRect(
            ring, topLeft = Offset(-out, -out), size = Size(this.size.width + 2 * out, this.size.height + 2 * out),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(5.dp.toPx() + out), style = Stroke(width),
          )
        } else Modifier)
        .pointerHoverIcon(PointerIcon.Hand)
        .hoverable(source)
        .semantics(mergeDescendants = true) {
          role = Role.Button
          liveRegion = LiveRegionMode.Polite
          stateDescription = look.label
          if (iconOnly) contentDescription = label
          onClick { copy(); true }
        }
        // One focus stop and one key handler: Enter or Space copies once per press. The pointer's press is a tap.
        .onKeyEvent { event ->
          val key = copyKeyName(event.key)
          if (keys.key(event.type == KeyEventType.KeyDown, key)) copy()
          key != null
        }
        .focusRequester(focus)
        .onFocusChanged { if (!it.isFocused) keys.letGo() }
        .focusable(interactionSource = source)
        // A click takes the keyboard too: Space then copies this button, not the one focused before.
        .pointerInput(Unit) { detectTapGestures(onTap = { focus.requestFocus(); copy() }) }
        .padding(horizontal = if (iconOnly) 0.dp else 7.dp, vertical = if (iconOnly) 0.dp else 1.dp),
      horizontalArrangement = if (iconOnly) Arrangement.Center else Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
      Canvas(Modifier.size(if (!iconOnly) 14.dp else if (size < 26.dp) 12.dp else 15.dp)) { if (look.icon == CopyIcon.COPY) copyGlyph(ink) else tickGlyph(ink) }
      if (!iconOnly) Text(look.label, color = ink, fontSize = 12.sp, maxLines = 1)
    }
  }
}

/** Two sheets, one over the other, as the board draws it on a grid of 14. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.copyGlyph(ink: Color) {
  val u = size.width / 14f
  val stroke = Stroke(width = 1.3f * u)
  drawRoundRect(ink, topLeft = Offset(4.5f * u, 4.5f * u), size = Size(7.5f * u, 7.5f * u), cornerRadius = androidx.compose.ui.geometry.CornerRadius(1.5f * u), style = stroke)
  val back = Path().apply {
    moveTo(9.5f * u, 4.5f * u); lineTo(9.5f * u, 3f * u)
    quadraticTo(9.5f * u, 1.5f * u, 8f * u, 1.5f * u); lineTo(3f * u, 1.5f * u)
    quadraticTo(1.5f * u, 1.5f * u, 1.5f * u, 3f * u); lineTo(1.5f * u, 8f * u)
    quadraticTo(1.5f * u, 9.5f * u, 3f * u, 9.5f * u); lineTo(4.5f * u, 9.5f * u)
  }
  drawPath(back, ink, style = stroke)
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.tickGlyph(ink: Color) {
  val u = size.width / 14f
  val path = Path().apply { moveTo(2.5f * u, 7.5f * u); lineTo(5.5f * u, 10.5f * u); lineTo(11.5f * u, 3.5f * u) }
  drawPath(path, ink, style = Stroke(width = 1.5f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** For the dev pictures only (the dev home only): every Copy button drawn as `hover`, `copied` or `ring`; null draws them as they are. Nothing is copied. */
internal object CopyButtonDev {
  val forced = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
}
