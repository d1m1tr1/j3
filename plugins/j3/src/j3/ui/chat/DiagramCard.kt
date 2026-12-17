package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import com.intellij.ide.impl.ProjectUtil
import com.intellij.util.ui.JBFont
import j3.diagram.DiagramLanguage
import j3.diagram.DiagramResult
import j3.diagram.Drawing
import j3.diagram.OVER_SIZE
import j3.diagram.TEXT_MAX
import j3.diagram.TOO_LARGE
import j3.diagram.Tone
import j3.ui.LocalHostPanel
import j3.ui.files.openDiagram
import j3.ui.kit.FOCUS_OFFSET_BUTTON
import j3.ui.kit.KIT_BASE
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace.dp
import j3.ui.kit.LocalKit
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitPress
import j3.ui.kit.partShown
import j3.ui.kit.rememberRowShown

const val SOURCE = "Source"
const val OPEN = "Open"

internal fun opensTab(look: CardLook, host: java.awt.Component?): Boolean = look.tools && host != null

data class CardLook(
  val head: String,
  val drawing: Drawing? = null,
  val description: String? = null,
  val tools: Boolean = false,
  val foot: List<String> = emptyList(),
  val footRed: Boolean = false,
)

/** An open fence always shows the source, even if another block has the same text. */
fun cardLook(arriving: Boolean, result: DiagramResult?): CardLook {
  if (arriving || result == null) return CardLook("Diagram")
  return when (result) {
    is DiagramResult.Drawn -> CardLook(result.title, result.drawing, result.description, tools = true)
    is DiagramResult.NotDrawn -> CardLook("Diagram", foot = listOf(result.words))
    is DiagramResult.Mistaken -> CardLook(result.title ?: "Diagram", foot = result.lines, footRed = true)
    is DiagramResult.TooLarge -> CardLook(result.title, foot = listOf(TOO_LARGE))
  }
}

/** Keep a choice by the text of the block while the card is out of view. */
class SourceShown(private val cap: Int = 256) {
  private val entries = LinkedHashMap<String, Unit>(16, 0.75f, true)

  @Synchronized
  fun shown(code: String): Boolean = entries[code] != null

  @Synchronized
  fun set(code: String, shown: Boolean) {
    if (!shown) {
      entries.remove(code)
      return
    }
    entries[code] = Unit
    if (entries.size > cap) entries.remove(entries.keys.first())
  }
}

internal val SourceChoices = SourceShown()

private const val MIN_SCALE = 0.5f

fun fitScale(width: Float, room: Float): Float =
  if (width <= room || room <= 0f) 1f else (room / width).coerceAtLeast(MIN_SCALE)

/** Compare at the smallest scale to avoid a scroll bar from rounding at an exact fit. */
fun scrolls(width: Float, room: Float): Boolean = room > 0f && width * MIN_SCALE > room

/** The dev sheet and the live card must ask for the same font and theme. */
internal fun diagramKey(language: DiagramLanguage, code: String, dark: Boolean) =
  DiagramKey(language, code, JBFont.label().family, dark)

@Composable
internal fun DiagramCard(
  block: MarkdownPart.Code,
  key: DiagramKey,
  read: suspend (DiagramKey) -> DiagramResult = { Diagrams.result(it) },
  copyButton: @Composable (() -> String, Boolean) -> Unit = { text, compact -> CopyButton(text, iconOnly = compact) },
) {
  var result by remember(key, block.arriving) {
    mutableStateOf(when {
      block.arriving -> null
      key.code.length > TEXT_MAX -> DiagramResult.Mistaken(null, listOf(OVER_SIZE))
      else -> Diagrams.store.get(key)
    })
  }
  if (!block.arriving && result == null) LaunchedEffect(key) { result = read(key) }
  val kit = LocalKit.current
  val initial = cardLook(block.arriving, result)
  val drawn = result as? DiagramResult.Drawn
  val host = LocalHostPanel.current
  var source by remember(block.code) { mutableStateOf(block.code.length <= TEXT_MAX && SourceChoices.shown(block.code)) }
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val density = LocalDensity.current
    val room = with(density) { (maxWidth - dp.s3 * 2).toSp().value }
    // Below 18 em, use the square Copy button so Source and Open keep their words.
    val compact = room < kit.type.secondary.size * 18
    val drawing = initial.drawing
    val natural = kit.type.body.size.toFloat() / KIT_BASE
    val width = (drawing?.width ?: 0f) * natural
    val scale = natural * fitScale(width, room)
    val look = if (drawing != null && !diagramFitsCanvas(drawing, with(density) { scale.sp.toPx() })) {
      cardLook(false, DiagramResult.TooLarge(initial.head))
    }
    else initial
    CodeCard(block, look.head, tools = {
      if (look.tools) HeadWord(SOURCE, source, compact) {
        source = !source
        SourceChoices.set(block.code, source)
      }
      copyButton({ block.code }, compact && look.tools)
      if (look.tools && drawn != null) HeadWord(OPEN, pressed = null, compact = compact) {
        val panel = host()
        if (!opensTab(look, panel)) return@HeadWord
        val project = ProjectUtil.getProjectForComponent(panel) ?: return@HeadWord
        openDiagram(project, drawn.kind, block.code, drawn.drawing, drawn.description, key.font)
      }
    }, foot = { if (look.foot.isNotEmpty()) DiagramFoot(look) }) {
      if (source || look.drawing == null) {
        DiagramSource(block.code)
      }
      else {
        val scroll = scrolls(width, room)
        val ground = Color(toneShade(Tone.GROUND).argb(key.dark))
        Box(
          Modifier.fillMaxWidth().background(ground).padding(horizontal = dp.s3, vertical = dp.s3 + dp.s0_5)
            .then(if (scroll) Modifier.horizontalScroll(rememberScrollState()) else Modifier),
          contentAlignment = if (scroll) Alignment.CenterStart else Alignment.Center,
        ) {
          DiagramCanvas(look.drawing, requireNotNull(look.description), scale)
        }
      }
    }
  }
}

/** Diagram source is plain code. In particular, a fence that is still open starts no highlighter. */
@Composable
private fun DiagramSource(code: String) {
  val kit = LocalKit.current
  BasicText(
    code, Modifier.fillMaxWidth().background(kit.colors.surfaceIsland).horizontalScroll(rememberScrollState()).padding(dp.s3),
    style = kit.text.code.copy(color = kit.colors.ink, fontFamily = kit.text.code.fontFamily ?: FontFamily.Monospace),
    softWrap = false,
  )
}

@Composable
private fun DiagramFoot(look: CardLook) {
  val kit = LocalKit.current
  val ink = if (look.footRed) kit.colors.danger else kit.colors.inkMuted
  Column(Modifier.fillMaxWidth().background(kit.colors.surfaceIsland)
           .drawBehind { drawLine(kit.colors.border, Offset.Zero, Offset(size.width, 0f)) }
           .padding(start = dp.s3, end = dp.s3, top = dp.s1_5, bottom = dp.s2)) {
    for (line in look.foot) BasicText(line, style = kit.text.secondary.copy(color = ink))
  }
}

@Composable
internal fun HeadWord(label: String, pressed: Boolean?, compact: Boolean = false, onPress: () -> Unit) {
  val kit = LocalKit.current
  val state = rememberRowShown()
  val shown = state.partShown()
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val ink = if (pressed == true || shown.hovered) kit.colors.ink else kit.colors.inkMuted
  BasicText(
    label,
    Modifier.background(if (shown.hovered) kit.colors.surfaceControl else Color.Transparent, shape)
      .kitFocusRing(shown.ring, shape, FOCUS_OFFSET_BUTTON)
      .pointerHoverIcon(PointerIcon.Hand)
      .kitPress(state, null, Role.Button, true, onPress, pressed)
      .padding(horizontal = if (compact) dp.s1 else dp.s2, vertical = dp.s0_5),
    style = kit.text.secondary.copy(color = ink), maxLines = 1,
  )
}
