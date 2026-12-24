package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import j3.review.FINDINGS_SHOWN
import j3.review.Finding
import j3.review.OpinionState
import j3.review.SecondOpinion
import j3.review.Severity
import j3.review.opinionLine
import j3.review.opinionNotes
import j3.review.reviewerWord
import j3.ui.details.LinkText
import j3.ui.kit.DotState
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitRing
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.RingKind
import j3.ui.kit.StatusDot
import j3.ui.shortElapsed
import kotlinx.coroutines.delay
import org.jetbrains.jewel.ui.component.Text

/** What the line of a second opinion and its findings can do. Each is the user's press; nothing is sent by one. */
internal class OpinionActions(
  /** Opens the review; null when its thread is gone. */
  val openReview: (() -> Unit)? = null,
  /** The picker of the row Reviewer, under the link at these bounds. A pick starts nothing. */
  val pick: ((Rect?) -> Unit)? = null,
  val openPlace: ((path: String, line: Int?) -> Unit)? = null,
  val add: (Finding) -> Unit = {},
  val dismiss: (index: Int, dismissed: Boolean) -> Unit = { _, _ -> },
)

/** Under this width the marks at the right of a finding stand under its words (board F4, 320 wide). */
private const val NARROW = 440
private const val SEVERITY_WIDTH = 64
private const val MARK = 16

/** The second opinion that the agent of the thread asked for: its line (board R6), what is to know of its files, and the findings (board F4). */
@Composable
internal fun OpinionView(opinion: SecondOpinion, actions: OpinionActions, frozenAt: Long? = null) {
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(S.s3)) {
    Column {
      OpinionHead(opinion, actions, frozenAt)
      if (opinion.state == OpinionState.UNFINISHED && opinion.why != null) MarkedLine({}) { Text(opinion.why, color = Kit.colors.inkMuted, style = Kit.type.chat) }
      for (note in opinionNotes(opinion)) MarkedLine({ StatusDot(DotState.Waiting) }) { Text(note, color = Kit.colors.inkMuted, style = Kit.type.chat) }
      if (opinion.state == OpinionState.DONE && !opinion.listed) MarkedLine({}) { Text(reviewerWord("find.noList", opinion.reviewer), color = Kit.colors.inkMuted, style = Kit.type.chat) }
    }
    if (opinion.findings.isNotEmpty()) Findings(opinion, actions)
  }
}

/** A line of the conversation with a mark before it: the words wrap beside the mark. */
@Composable
private fun MarkedLine(mark: @Composable () -> Unit, words: @Composable () -> Unit) {
  Row(Modifier.fillMaxWidth().heightIn(min = 24.dp), horizontalArrangement = Arrangement.spacedBy(S.s2)) {
    Box(Modifier.size(MARK.dp, 24.dp), contentAlignment = Alignment.Center) { mark() }
    Box(Modifier.weight(1f).padding(vertical = S.s0_5)) { words() }
  }
}

@Composable
private fun OpinionHead(opinion: SecondOpinion, actions: OpinionActions, frozenAt: Long?) {
  val runs = opinion.state == OpinionState.RUNS
  val now by produceState(frozenAt ?: System.currentTimeMillis(), runs, frozenAt) {
    while (runs && frozenAt == null) {
      value = System.currentTimeMillis()
      delay(1_000)
    }
  }
  val said = opinionLine(opinion)
  val time = if (runs && !opinion.waits) " · " + shortElapsed((now - opinion.at) / 1000) else ""
  // The time is not read out each second: a screen reader hears of the start and the end.
  val spoken = reviewerWord("opinion.head") + ". " + said
  Row(Modifier.fillMaxWidth().heightIn(min = 24.dp), horizontalArrangement = Arrangement.spacedBy(S.s2)) {
    Box(Modifier.size(MARK.dp, 24.dp), contentAlignment = Alignment.Center) { OpinionMark(opinion) }
    Text(
      buildAnnotatedString {
        withStyle(SpanStyle(color = Kit.colors.ink)) { append(reviewerWord("opinion.head")) }
        append(" · $said$time")
      },
      color = Kit.colors.inkMuted, style = Kit.type.chat,
      modifier = Modifier.weight(1f, fill = false).semantics { contentDescription = spoken; liveRegion = LiveRegionMode.Polite },
    )
    DisableSelection {
      if (opinion.state == OpinionState.NOT_ASKED) actions.pick?.let { pick ->
        var at by remember { mutableStateOf<Rect?>(null) }
        LinkText(reviewerWord("opinion.pick"), Modifier.onGloballyPositioned { at = it.boundsInRoot() }, style = Kit.type.chat) { pick(at) }
      }
      else actions.openReview?.let { open -> LinkText(reviewerWord("opinion.open"), style = Kit.type.chat) { open() } }
    }
  }
}

@Composable
private fun OpinionMark(opinion: SecondOpinion) {
  val colors = Kit.colors
  when {
    opinion.waits -> StatusDot(DotState.Waiting)
    opinion.state == OpinionState.RUNS -> KitRing(RingKind.Live, colors.inkMuted, 12, turning = true, liveSinceMs = opinion.at, identity = opinion.review)
    opinion.state == OpinionState.DONE -> Canvas(Modifier.size(MARK.dp)) { checkGlyph(colors.success) }
    opinion.state == OpinionState.UNFINISHED -> Canvas(Modifier.size(MARK.dp)) { crossGlyph(colors.danger) }
    else -> StatusDot(DotState.Idle)
  }
}

@Composable
private fun Findings(opinion: SecondOpinion, actions: OpinionActions) {
  val shape = RoundedCornerShape(KitRadius.dp.card)
  var all by rememberSaveable(opinion.review) { mutableStateOf(false) }
  val shown = if (all) opinion.findings else opinion.findings.take(FINDINGS_SHOWN)
  Column(verticalArrangement = Arrangement.spacedBy(S.s2)) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
      val narrow = maxWidth < NARROW.dp
      Column(Modifier.fillMaxWidth().clip(shape).border(KitSpace.stroke, Kit.colors.border, shape)) {
        shown.forEachIndexed { index, finding ->
          if (index > 0) Box(Modifier.fillMaxWidth().padding(horizontal = KitSpace.stroke).heightIn(min = KitSpace.stroke, max = KitSpace.stroke).background(Kit.colors.border))
          FindingRow(finding, narrow, actions, dismiss = { actions.dismiss(index, it) })
        }
      }
    }
    val more = opinion.findings.size - shown.size
    if (more > 0) DisableSelection { LinkText(reviewerWord("find.more", more.toString())) { all = true } }
  }
}

@Composable
private fun FindingRow(finding: Finding, narrow: Boolean, actions: OpinionActions, dismiss: (Boolean) -> Unit) {
  val colors = Kit.colors
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  var inside by remember { mutableStateOf(false) }
  val acts = (hovered || inside) && !finding.dismissed
  val ink = if (finding.dismissed) colors.inkMuted else colors.ink
  val severity = reviewerWord("find." + finding.severity.word)
  val sure = reviewerWord(if (finding.changed) "find.lineChanged" else if (finding.sure) "find.sure" else "find.unsure")
  val spoken = listOfNotNull(severity, finding.title, finding.place, finding.why.ifBlank { null }, if (finding.dismissed) reviewerWord("find.dismissed") else sure).joinToString(". ")
  @Composable
  fun End() = DisableSelection {
    Row(horizontalArrangement = Arrangement.spacedBy(if (finding.dismissed) S.s1 else S.s3), verticalAlignment = Alignment.CenterVertically) {
      when {
        finding.dismissed -> {
          Text(reviewerWord("find.dismissed") + " ·", color = colors.inkMuted, style = Kit.type.secondary, maxLines = 1, softWrap = false)
          LinkText(reviewerWord("find.undo"), small = true, said = reviewerWord("find.undo") + ". " + finding.title) { dismiss(false) }
        }
        acts -> {
          LinkText(reviewerWord("find.add"), small = true, said = reviewerWord("find.add") + ". " + finding.title) { actions.add(finding) }
          LinkText(reviewerWord("find.dismiss"), small = true, said = reviewerWord("find.dismiss") + ". " + finding.title) { dismiss(true) }
        }
        else -> Text(sure, color = colors.inkMuted, style = Kit.type.secondary, maxLines = 1, softWrap = false)
      }
    }
  }
  Column(
    Modifier.fillMaxWidth().background(if (acts) colors.surfaceControl else colors.surfaceIsland).hoverable(source)
      .onFocusChanged { inside = it.hasFocus }.focusable().semantics {
        contentDescription = spoken
        // The place is a link inside the words, which a screen reader cannot press.
        val open = actions.openPlace
        if (finding.path != null && open != null) onClick(reviewerWord("find.open", finding.place!!)) { open(finding.path, finding.line); true }
      }.padding(horizontal = S.s3, vertical = S.s2),
    verticalArrangement = Arrangement.spacedBy(S.s0_5),
  ) {
    Row(horizontalArrangement = Arrangement.spacedBy(S.s2)) {
      Row(Modifier.width(SEVERITY_WIDTH.dp).alignByBaseline(), horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalAlignment = Alignment.CenterVertically) {
        StatusDot(when (finding.severity) { Severity.HIGH -> DotState.Failed; Severity.MEDIUM -> DotState.Waiting; Severity.LOW -> DotState.Idle })
        Text(severity, color = ink, style = Kit.type.secondary, maxLines = 1, softWrap = false)
      }
      Text(finding.title, color = ink, style = Kit.type.chat.copy(textDecoration = if (finding.dismissed) TextDecoration.LineThrough else null), modifier = Modifier.weight(1f).alignByBaseline())
      if (!narrow) Box(Modifier.alignByBaseline()) { End() }
    }
    Why(finding, actions, if (narrow) Modifier else Modifier.padding(start = SEVERITY_WIDTH.dp + S.s2))
    if (narrow) End()
  }
}

/** `src/cart/Totals.kt:48 · It rounds each line`: the place opens the file there. */
@Composable
private fun Why(finding: Finding, actions: OpinionActions, modifier: Modifier) {
  val place = finding.place
  if (place == null && finding.why.isBlank()) return
  val colors = Kit.colors
  val code = Kit.type.code
  val open = actions.openPlace
  Text(
    buildAnnotatedString {
      if (place != null) {
        val look = SpanStyle(color = if (open == null) colors.inkMuted else colors.link, fontFamily = code.fontFamily, fontSize = code.fontSize)
        if (open == null) withStyle(look) { append(place) }
        else withLink(LinkAnnotation.Clickable("place", TextLinkStyles(look, focusedStyle = look.copy(background = colors.selection))) { open(finding.path!!, finding.line) }) { append(place) }
        if (finding.why.isNotBlank()) append(" · ")
      }
      append(finding.why)
    },
    color = colors.inkMuted, style = Kit.type.secondary, modifier = modifier,
  )
}
