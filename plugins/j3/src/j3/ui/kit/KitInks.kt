package j3.ui.kit

import androidx.compose.ui.graphics.Color
import j3.ui.Ink
import j3.ui.QUIET_CONTRAST
import j3.ui.TEXT_CONTRAST
import kotlin.math.roundToInt

/** A Compose colour of the kit as `0xRRGGBB`. */
fun Color.kitRgb(): Int = ((red * 255).roundToInt() shl 16) or ((green * 255).roundToInt() shl 8) or (blue * 255).roundToInt()

/** The kinds of mark a row can carry beside its words: a state's dot, a project's mark, the glyph of a merged pull request. */
enum class KitMark { Working, Waiting, Failed, Idle, Project, PrMerged, Label }

/**
 * The colour of a mark of colour [color] and kind [mark] on a selected row. A state's dot keeps its colour (the
 * user's ruling), except Idle, whose `inkSubtle` is under 3 to 1 on the dark selection: it takes
 * `inkOnSelectionMuted` (plan, Call 6). In High Contrast every mark on the selection is the selection's ink, white
 * on `#3333FF` (spec 3.6: the state keeps its word and icon, only its colour goes).
 */
fun markOnSelection(mark: KitMark, color: Color, mode: KitMode, colors: KitColors): Color = when {
  mode == KitMode.HighContrast -> colors.ink
  mark == KitMark.Idle -> colors.inkOnSelectionMuted
  else -> color
}

/**
 * The colour of a state word on a selected row: the row's own text colour, `ink` (the user's ruling). The word stays;
 * its dot keeps the state's colour ([markOnSelection]).
 */
fun stateWordOnSelection(colors: KitColors): Color = colors.ink

/**
 * The track of a toggle that is off. The user keeps `borderStrong` (2.1 to 1 on the dark island, a non-text part:
 * the thumb in `ink` carries the state). High Contrast draws the platform's black track with an outline, and its
 * thumb in `ink` on black.
 */
fun toggleOffTrack(mode: KitMode, colors: KitColors): Color = if (mode == KitMode.HighContrast) colors.surfaceIsland else colors.borderStrong

/** The name of white on the accent, the one pair the user flagged and kept under 4.5 to 1 ([j3.ui.KNOWN_LOW_CONTRAST]). */
const val PRIMARY_BUTTON = "primary button"

/**
 * The track of a toggle that is disabled: the user's `border`. High Contrast draws the platform's black track with
 * its disabled outline, so the `inkSubtle` thumb (HC's orange) stands on black.
 */
fun toggleDisabledTrack(mode: KitMode, colors: KitColors): Color = if (mode == KitMode.HighContrast) colors.surfaceIsland else colors.border

/**
 * Every ink a part of the kit draws on the ground it stands on, in [mode], with its floor: 4.5 to 1 for words,
 * 3 to 1 for placeholders, disabled words and marks that are not words. The names begin with what the pair is
 * (`text`, `placeholder`, `disabled`, `state`, `link`, `primary button`, `agent`, `chip`, `live`, `diff`, `tint`, `mark`,
 * `focus`, `toggle`) so a test can see that none is quietly missing. Tints High Contrast does not have are left out.
 */
fun kitInks(mode: KitMode, colors: KitColors): List<Ink> {
  val inks = ArrayList<Ink>()
  fun add(name: String, text: Color, ground: Color?, limit: Double = TEXT_CONTRAST) {
    if (ground != null) inks.add(Ink(name, text.kitRgb(), ground.kitRgb(), limit))
  }
  val c = colors
  val grounds = listOf("surfaceIsland" to c.surfaceIsland, "surfaceFrame" to c.surfaceFrame, "surfaceControl" to c.surfaceControl, "surfaceSunken" to c.surfaceSunken)
  for ((name, ground) in grounds) {
    add("text ink on $name", c.ink, ground)
    add("text inkMuted on $name", c.inkMuted, ground)
  }
  add("text ink on selection", c.ink, c.selection)
  add("text inkOnSelectionMuted on selection", c.inkOnSelectionMuted, c.selection)
  add("text inkSubtle on surfaceIsland", c.inkSubtle, c.surfaceIsland)
  add("placeholder inkSubtle on surfaceIsland", c.inkSubtle, c.surfaceIsland, QUIET_CONTRAST)
  add("placeholder inkSubtle on surfaceFrame", c.inkSubtle, c.surfaceFrame, QUIET_CONTRAST)
  add("disabled inkSubtle on surfaceIsland", c.inkSubtle, c.surfaceIsland, QUIET_CONTRAST)
  val states = listOf("success" to c.success, "warning" to c.warning, "danger" to c.danger)
  for ((state, color) in states) {
    for ((name, ground) in grounds.take(3)) add("state $state on $name", color, ground)
    add("state $state word on selection", stateWordOnSelection(c), c.selection)
  }
  for ((link, color) in listOf("link" to c.link, "accentText" to c.accentText)) {
    add("link $link on surfaceIsland", color, c.surfaceIsland)
    add("link $link on surfaceControl", color, c.surfaceControl)
  }
  add(PRIMARY_BUTTON, c.inkOnAccent, c.accent)
  add("$PRIMARY_BUTTON hover", c.inkOnAccent, c.accentHover)
  val agents = listOf(
    "claude" to c.agentClaude, "codex" to c.agentCodex, "opencode" to c.agentOpencode, "gemini" to c.agentGemini,
    "copilot" to c.agentCopilot, "grok" to c.agentGrok, "antigravity" to c.agentAntigravity,
  )
  for ((agent, ground) in agents) add("agent $agent inkOnAgent", c.inkOnAgent, ground)
  add("agent replay ink", c.ink, c.agentReplay)
  add("chip ink on surfaceControl", c.ink, c.surfaceControl)
  add("live success on successSurface", c.success, c.successSurface)
  add("live ink on successSurface", c.ink, c.successSurface)
  for ((name, ground) in listOf("diffAdded" to c.diffAdded, "diffRemoved" to c.diffRemoved)) {
    add("diff ink on $name", c.ink, ground)
    add("diff inkMuted on $name", c.inkMuted, ground)
  }
  for ((name, ground) in listOf("selectionQuiet" to c.selectionQuiet, "repoTag1" to c.repoTag1, "repoTag2" to c.repoTag2)) {
    add("tint ink on $name", c.ink, ground)
  }
  val dots = listOf(KitMark.Working to c.success, KitMark.Waiting to c.warning, KitMark.Failed to c.danger, KitMark.Idle to c.inkSubtle)
  for ((mark, color) in dots) {
    add("mark dot $mark on surfaceIsland", color, c.surfaceIsland, QUIET_CONTRAST)
    add("mark dot $mark on surfaceControl", color, c.surfaceControl, QUIET_CONTRAST)
    add("mark dot $mark on selection", markOnSelection(mark, color, mode, c), c.selection, QUIET_CONTRAST)
  }
  for ((index, color) in c.projects.withIndex()) {
    add("mark project${index + 1} on surfaceIsland", color, c.surfaceIsland, QUIET_CONTRAST)
    add("mark project${index + 1} on surfaceControl", color, c.surfaceControl, QUIET_CONTRAST)
    add("mark project${index + 1} on selection", markOnSelection(KitMark.Project, color, mode, c), c.selection, QUIET_CONTRAST)
  }
  // The label bar of a row: the board's colours, unchanged (Ruling 1 of #47). On a selected row in High Contrast it is
  // white, as every mark there. In j3 Light and j3 Dark the colours on the hover and the selection grounds are not
  // pairs yet: some measure under 3 to 1 there (dark Red and Purple on the selection, light Yellow on both), and the
  // ruling keeps the colours. That is the lead's question (#47, Run 2).
  val dark = mode != KitMode.Light
  for (label in KitLabels.names) {
    val color = kitColor(KitLabels.of(label, dark)!!)
    add("mark label $label on surfaceIsland", color, c.surfaceIsland, QUIET_CONTRAST)
    if (mode == KitMode.HighContrast) {
      add("mark label $label on surfaceControl", color, c.surfaceControl, QUIET_CONTRAST)
      add("mark label $label on selection", markOnSelection(KitMark.Label, color, mode, c), c.selection, QUIET_CONTRAST)
    }
  }
  // An icon button under the pointer on a hovered row (High Contrast draws its outline, no ground).
  if (c.hoverOutline == null) add("text ink on border", c.ink, c.border)
  add("mark prMerged on surfaceControl", c.prMerged, c.surfaceControl, QUIET_CONTRAST)
  add("mark prMerged on selection", markOnSelection(KitMark.PrMerged, c.prMerged, mode, c), c.selection, QUIET_CONTRAST)
  add("mark run glyph on surfaceIsland", runGlyphColor(ButtonKind.Default, true, c), c.surfaceIsland, QUIET_CONTRAST)
  add("mark run glyph on surfaceControl", runGlyphColor(ButtonKind.Default, true, c), c.surfaceControl, QUIET_CONTRAST)
  add("mark run glyph on accent", runGlyphColor(ButtonKind.Primary, true, c), c.accent, QUIET_CONTRAST)
  add("focus focusRing on surfaceIsland", c.focusRing, c.surfaceIsland, QUIET_CONTRAST)
  add("focus focusRing on surfaceFrame", c.focusRing, c.surfaceFrame, QUIET_CONTRAST)
  // The thumb carries the state of a toggle that is off; its track is the user's `borderStrong` (not a pair: see toggleOffTrack).
  add("toggle thumb ink on the off track", c.ink, toggleOffTrack(mode, c), QUIET_CONTRAST)
  add("toggle thumb inkOnAccent on accent", c.inkOnAccent, c.accent, QUIET_CONTRAST)
  add("toggle disabled thumb inkSubtle on its track", c.inkSubtle, toggleDisabledTrack(mode, c), QUIET_CONTRAST)
  // The thread row of version A, from its own look (KitThreadRow.kt).
  threadRowInks(mode, c) { name, text, ground, limit -> add(name, text, ground, limit) }
  // Not here: the disabled round button of bundle.css, a `surfaceIsland` glyph on a `borderStrong` disc (1.6 light,
  // 2.1 dark). A disabled control that is not words has no floor in WCAG 1.4.11; its look is the user's question
  // (Task 10 builds it).
  return inks
}

/**
 * The label colours on the hover ground and on the selection in j3 Light and j3 Dark, at 3 to 1: the pairs that
 * [kitInks] does not hold yet. Four measure under 3 to 1 (dark Red and Purple on the selection, light Yellow on both
 * grounds), and Ruling 1 of #47 keeps the colours. The lead decides; until then a test keeps these four visible and
 * fails on a fifth.
 */
fun labelInksAsked(mode: KitMode, colors: KitColors): List<Ink> {
  if (mode == KitMode.HighContrast) return emptyList()
  val dark = mode == KitMode.Dark
  return KitLabels.names.flatMap { label ->
    val color = kitColor(KitLabels.of(label, dark)!!).kitRgb()
    listOf(
      Ink("mark label $label on surfaceControl", color, colors.surfaceControl.kitRgb(), QUIET_CONTRAST),
      Ink("mark label $label on selection", color, colors.selection.kitRgb(), QUIET_CONTRAST),
    )
  }
}
