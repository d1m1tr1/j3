package j3.ui.kit

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * One colour token of the user's system: its [light] and [dark] values as `0xRRGGBB`, and its [cssName] in the
 * user's `tokens.json`. The values are the user's; `project-1` to `project-8`, `pr-merged` and `diff-removed` are
 * the tokens the user asked for later (the spec's Rulings), kept beside the user's file in `tokens-added.json`.
 * `KitTokensTest` checks every value against both files.
 */
enum class KitColor(val light: Int, val dark: Int, val cssName: String) {
  SurfaceFrame(0xF2F3F5, 0x131416, "surface-frame"),
  SurfaceIsland(0xFFFFFF, 0x1E1F22, "surface-island"),
  SurfaceSunken(0xF7F8FA, 0x191A1C, "surface-sunken"),
  SurfaceControl(0xEBECF0, 0x2B2D30, "surface-control"),
  Border(0xE1E3E8, 0x393B40, "border"),
  BorderStrong(0xC9CCD3, 0x4F5156, "border-strong"),
  Ink(0x1E1F22, 0xDFE1E5, "ink"),
  InkMuted(0x5F6370, 0x9EA0A7, "ink-muted"),
  InkSubtle(0x6C707E, 0x868A91, "ink-subtle"),
  InkOnSelectionMuted(0x3D4150, 0xC5C8CF, "ink-on-selection-muted"),
  InkOnAccent(0xFFFFFF, 0xFFFFFF, "ink-on-accent"),
  InkOnAgent(0xFFFFFF, 0x1E1F22, "ink-on-agent"),
  Accent(0x3574F0, 0x4573E8, "accent"),
  AccentText(0x2F5FC9, 0x759AF3, "accent-text"),
  Link(0x2E55A3, 0x7BA0F7, "link"),
  Selection(0xD4E2FF, 0x32426B, "selection"),
  SelectionQuiet(0xEDF3FF, 0x1E2335, "selection-quiet"),

  /** The user's file says `{accent}`. */
  FocusRing(0x3574F0, 0x4573E8, "focus-ring"),
  Success(0x1F7A35, 0x8EC288, "success"),
  SuccessSurface(0xE6F4E8, 0x29332A, "success-surface"),
  DiffAdded(0xE4F3E6, 0x2A392C, "diff-added"),
  DiffRemoved(0xFBE4E4, 0x432A2C, "diff-removed"),
  Warning(0x8F5C00, 0xEBC76D, "warning"),
  Danger(0xC22E3C, 0xE2918E, "danger"),
  GitLane1(0x3F7F8F, 0x528897, "git-lane-1"),
  GitLane2(0x6C7A26, 0x8C994B, "git-lane-2"),
  RepoTag1(0xE3E1F7, 0x373271, "repo-tag-1"),
  RepoTag2(0xF3E6DF, 0x5D453A, "repo-tag-2"),
  AgentClaude(0xB0582A, 0xD48C5F, "agent-claude"),
  AgentCodex(0x2F5FC9, 0x759AF3, "agent-codex"),
  AgentOpencode(0x3D7A37, 0x72AB6C, "agent-opencode"),
  AgentGemini(0x2B7A72, 0x6AB1A9, "agent-gemini"),
  AgentCopilot(0x7A4CC2, 0x9D73DF, "agent-copilot"),
  AgentGrok(0x80630F, 0xD0AF65, "agent-grok"),
  AgentAntigravity(0xA33F8A, 0xC876B2, "agent-antigravity"),
  AgentReplay(0x8A8F9A, 0x4F5156, "agent-replay"),
  Project1(0x2C6F94, 0x5FA3C9, "project-1"),
  Project2(0x7247B8, 0xB593E0, "project-2"),
  Project3(0xA8435D, 0xD98A9E, "project-3"),
  Project4(0x865F12, 0xC9A25A, "project-4"),
  Project5(0x2B7A62, 0x6DB39B, "project-5"),
  Project6(0x4256B8, 0x8A9DE0, "project-6"),
  Project7(0x94418F, 0xC47FC0, "project-7"),
  Project8(0x5F6420, 0xA3A86A, "project-8"),
  PrMerged(0x7247C4, 0xB294F2, "pr-merged");

  /** The value of the theme that is [dark] or light, as `0xRRGGBB`. */
  fun of(dark: Boolean): Int = if (dark) this.dark else light

  companion object {
    /** The project ramp, `project-1` to `project-8`, in order. */
    val projects: List<KitColor> = listOf(Project1, Project2, Project3, Project4, Project5, Project6, Project7, Project8)
  }
}

/** The user's spacing scale (`space-*`), in px at 100 %. [dp] has the same values for Compose. */
object KitSpace {
  val stroke = 1.dp

  const val s0_5 = 2
  const val s1 = 4
  const val s1_5 = 6
  const val s2 = 8
  const val s3 = 12
  const val s4 = 16
  const val s6 = 24
  const val s8 = 32

  /** The scale for Compose. */
  @Suppress("ClassName")
  object dp {
    val s0_5: Dp = KitSpace.s0_5.dp
    val s1: Dp = KitSpace.s1.dp
    val s1_5: Dp = KitSpace.s1_5.dp
    val s2: Dp = KitSpace.s2.dp
    val s3: Dp = KitSpace.s3.dp
    val s4: Dp = KitSpace.s4.dp
    val s6: Dp = KitSpace.s6.dp
    val s8: Dp = KitSpace.s8.dp
  }
}

/** The user's radii (`radius-*`), in px at 100 %. [dp] has the same values for Compose. */
object KitRadius {
  const val control = 4
  const val card = 6
  const val popup = 8
  const val panel = 10

  /** The radii for Compose. */
  @Suppress("ClassName")
  object dp {
    val control: Dp = KitRadius.control.dp
    val card: Dp = KitRadius.card.dp
    val popup: Dp = KitRadius.popup.dp
    val panel: Dp = KitRadius.panel.dp
  }
}

/** A shadow: [y] down, [blur], in the colour [rgb] (`0xRRGGBB`) at [alphaPercent] % opacity. */
data class KitShadowSpec(val y: Int, val blur: Int, val rgb: Int, val alphaPercent: Int)

/** The user's `shadow-popup`: 8 down, 24 blur; black at 50 % in dark, `#0F1428` at 16 % in light. */
object KitShadow {
  val popupDark: KitShadowSpec = KitShadowSpec(y = 8, blur = 24, rgb = 0x000000, alphaPercent = 50)
  val popupLight: KitShadowSpec = KitShadowSpec(y = 8, blur = 24, rgb = 0x0F1428, alphaPercent = 16)

  /** The popup shadow of the theme that is [dark] or light. */
  fun of(dark: Boolean): KitShadowSpec = if (dark) popupDark else popupLight
}

/** How much of each channel of the accent a hovered primary button keeps, in %: it darkens, as the platform's default button does. */
const val ACCENT_HOVER_PERCENT = 92

/** [rgb] (`0xRRGGBB`) with each channel times [percent] / 100, rounded half up and held at 255. Integers only. */
fun scaleChannels(rgb: Int, percent: Int): Int {
  require(percent >= 0) { "a negative share of a channel: $percent" }
  fun channel(shift: Int): Int = minOf(255, ((rgb shr shift and 0xFF) * percent + 50) / 100)
  return (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

/**
 * The ground of a hovered primary button: [accent] darkened by 8 % per channel. Derived, not a token. The user's
 * `bundle.css` lightens it (`brightness(1.08)`), which drops white text under 4 to 1; the lead ruled that it darkens
 * (plan Ruling 3), which keeps white text over 4.5 to 1 in both themes.
 */
fun accentHover(accent: Int): Int = scaleChannels(accent, ACCENT_HOVER_PERCENT)
