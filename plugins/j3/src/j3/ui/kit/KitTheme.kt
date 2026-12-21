package j3.ui.kit

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import org.jetbrains.jewel.foundation.theme.JewelTheme
import kotlin.math.roundToInt

/** Which values the kit draws in: the user's light or dark ones, or High Contrast's, read from the theme's keys. */
enum class KitMode { Light, Dark, HighContrast }

/** The id of the platform's High Contrast theme. */
const val HIGH_CONTRAST_THEME = "JetBrainsHighContrastTheme"

/** The mode for the theme that is on: [themeId] [HIGH_CONTRAST_THEME] is High Contrast; any other theme goes by [dark]. */
fun kitMode(themeId: String?, dark: Boolean): KitMode = when {
  themeId == HIGH_CONTRAST_THEME -> KitMode.HighContrast
  dark -> KitMode.Dark
  else -> KitMode.Light
}

/**
 * The colours the parts draw, resolved for one mode. The names are those of [KitColor]. High Contrast has no tints
 * ([successSurface], [selectionQuiet], [diffAdded], [diffRemoved] and [shadow] are null there) and has a
 * [hoverOutline] in place of a hover ground (null elsewhere). [selectionInactive] is the selection of a list that
 * does not have focus. [radiusPanel] and [frameGap] are the corner of an island and the gap between islands, in px.
 */
@Immutable
data class KitColors(
  val surfaceFrame: Color,
  val surfaceIsland: Color,
  val surfaceSunken: Color,
  val surfaceControl: Color,
  val border: Color,
  val borderStrong: Color,
  val ink: Color,
  val inkMuted: Color,
  val inkSubtle: Color,
  val inkOnSelectionMuted: Color,
  val inkOnAccent: Color,
  val inkOnAgent: Color,
  val accent: Color,
  val accentText: Color,
  val link: Color,
  val selection: Color,
  val selectionQuiet: Color?,
  val focusRing: Color,
  val success: Color,
  val successSurface: Color?,
  val diffAdded: Color?,
  val diffRemoved: Color?,
  val warning: Color,
  val danger: Color,
  val gitLane1: Color,
  val gitLane2: Color,
  val repoTag1: Color,
  val repoTag2: Color,
  val agentClaude: Color,
  val agentCodex: Color,
  val agentOpencode: Color,
  val agentGemini: Color,
  val agentCopilot: Color,
  val agentGrok: Color,
  val agentAntigravity: Color,
  val agentReplay: Color,
  val projects: List<Color>,
  val prMerged: Color,
  val selectionInactive: Color,
  val hoverOutline: Color?,
  val accentHover: Color,
  val shadow: KitShadowSpec?,
  val radiusPanel: Int,
  val frameGap: Int,
  /** High Contrast's edges of a field with an error or a warning, focused and not (the platform's `Component.*FocusColor`); null elsewhere. */
  val fieldErrorFocus: Color? = null,
  val fieldErrorInactive: Color? = null,
  val fieldWarningFocus: Color? = null,
  val fieldWarningInactive: Color? = null,
)

/** `0xRRGGBB` as an opaque Compose colour. */
fun kitColor(rgb: Int): Color = Color(0xFF000000.toInt() or (rgb and 0xFFFFFF))

/** The gap between islands, the platform's `Island.borderWidth`: the user's frame gap. */
const val FRAME_GAP = KitSpace.s1_5

/** Light or dark: the user's values, as [KitColor] has them. */
fun kitColors(dark: Boolean): KitColors {
  fun c(token: KitColor) = kitColor(token.of(dark))
  return KitColors(
    surfaceFrame = c(KitColor.SurfaceFrame), surfaceIsland = c(KitColor.SurfaceIsland), surfaceSunken = c(KitColor.SurfaceSunken),
    surfaceControl = c(KitColor.SurfaceControl), border = c(KitColor.Border), borderStrong = c(KitColor.BorderStrong),
    ink = c(KitColor.Ink), inkMuted = c(KitColor.InkMuted), inkSubtle = c(KitColor.InkSubtle),
    inkOnSelectionMuted = c(KitColor.InkOnSelectionMuted), inkOnAccent = c(KitColor.InkOnAccent), inkOnAgent = c(KitColor.InkOnAgent),
    accent = c(KitColor.Accent), accentText = c(KitColor.AccentText), link = c(KitColor.Link), selection = c(KitColor.Selection),
    selectionQuiet = c(KitColor.SelectionQuiet), focusRing = c(KitColor.FocusRing), success = c(KitColor.Success),
    successSurface = c(KitColor.SuccessSurface), diffAdded = c(KitColor.DiffAdded), diffRemoved = c(KitColor.DiffRemoved),
    warning = c(KitColor.Warning), danger = c(KitColor.Danger), gitLane1 = c(KitColor.GitLane1), gitLane2 = c(KitColor.GitLane2),
    repoTag1 = c(KitColor.RepoTag1), repoTag2 = c(KitColor.RepoTag2), agentClaude = c(KitColor.AgentClaude),
    agentCodex = c(KitColor.AgentCodex), agentOpencode = c(KitColor.AgentOpencode), agentGemini = c(KitColor.AgentGemini),
    agentCopilot = c(KitColor.AgentCopilot), agentGrok = c(KitColor.AgentGrok), agentAntigravity = c(KitColor.AgentAntigravity),
    agentReplay = c(KitColor.AgentReplay), projects = KitColor.projects.map(::c), prMerged = c(KitColor.PrMerged),
    selectionInactive = c(KitColor.Selection), hoverOutline = null, accentHover = kitColor(accentHover(KitColor.Accent.of(dark))),
    shadow = KitShadow.of(dark), radiusPanel = KitRadius.panel, frameGap = FRAME_GAP,
  )
}

/**
 * The theme keys High Contrast is read from (spec 3.6), as the theme file has them: `*.x` is a default of the `ui`
 * part for every key that ends in `x`. [HC_APP_KEYS] names the key the running app is asked for in its place.
 */
object HcKeys {
  const val BACKGROUND = "*.background"
  const val FOREGROUND = "*.foreground"
  const val INFO = "*.infoForeground"
  const val SELECTION = "*.selectionBackground"
  const val SELECTION_INACTIVE = "*.selectionInactiveBackground"
  const val SUCCESS = "*.successForeground"
  const val ERROR = "*.errorForeground"
  const val WARNING = "Label.warningForeground"
  const val ACCENT = "Button.default.startBackground"
  const val ON_ACCENT = "Button.default.foreground"
  const val FOCUS = "*.focusColor"
  const val HOVER = "*.hoverBorderColor"
  const val LINK = "Link.activeForeground"
  const val BORDER = "Borders.color"
  const val ARC = "Island.arc"
  const val GAP = "Islands.emptyGap"
  const val ERROR_FOCUS = "Component.errorFocusColor"
  const val ERROR_INACTIVE = "Component.inactiveErrorFocusColor"
  const val WARNING_FOCUS = "Component.warningFocusColor"
  const val WARNING_INACTIVE = "Component.inactiveWarningFocusColor"
}

/** For the running app: the key that is asked in place of a `*.x` key of [HcKeys], which the app has only under full names. */
val HC_APP_KEYS: Map<String, String> = mapOf(
  HcKeys.BACKGROUND to "Panel.background",
  HcKeys.FOREGROUND to "Label.foreground",
  HcKeys.INFO to "Label.infoForeground",
  HcKeys.SELECTION to "List.selectionBackground",
  HcKeys.SELECTION_INACTIVE to "List.selectionInactiveBackground",
  HcKeys.SUCCESS to "Label.successForeground",
  HcKeys.ERROR to "Label.errorForeground",
  HcKeys.FOCUS to "Component.focusColor",
  HcKeys.HOVER to "Button.hoverBorderColor",
)

/**
 * High Contrast from the theme's keys (spec 3.6). [key] gives the value of a key of [HcKeys] as `0xRRGGBB` (or the
 * number of `Island.arc` and `Islands.emptyGap`), or null when the theme has none; a key that is missing takes the
 * dark kit's value, never a transparent one. HC has no tints and no shadow, and hovers with an outline. The colours
 * HC does not name (agents, projects, lanes, tags, `accentText`, `prMerged`) are the dark kit's.
 */
fun hcColors(key: (String) -> Int?): KitColors {
  val dark = kitColors(dark = true)
  fun c(name: String, fallback: Color): Color = key(name)?.let(::kitColor) ?: fallback
  val background = c(HcKeys.BACKGROUND, dark.surfaceIsland)
  val foreground = c(HcKeys.FOREGROUND, dark.ink)
  val border = c(HcKeys.BORDER, dark.border)
  val accent = c(HcKeys.ACCENT, dark.accent)
  val info = c(HcKeys.INFO, dark.inkSubtle)
  return dark.copy(
    surfaceFrame = background, surfaceIsland = background, surfaceSunken = background, surfaceControl = background,
    border = border, borderStrong = border,
    ink = foreground, inkMuted = foreground, inkOnSelectionMuted = foreground, inkSubtle = info,
    inkOnAccent = c(HcKeys.ON_ACCENT, dark.inkOnAccent), accent = accent, focusRing = c(HcKeys.FOCUS, dark.focusRing),
    link = c(HcKeys.LINK, dark.link),
    selection = c(HcKeys.SELECTION, dark.selection), selectionInactive = c(HcKeys.SELECTION_INACTIVE, dark.selection),
    success = c(HcKeys.SUCCESS, dark.success), danger = c(HcKeys.ERROR, dark.danger), warning = c(HcKeys.WARNING, info),
    successSurface = null, selectionQuiet = null, diffAdded = null, diffRemoved = null, shadow = null,
    hoverOutline = c(HcKeys.HOVER, accent), accentHover = kitColor(accentHover(accent.rgb())),
    radiusPanel = key(HcKeys.ARC)?.let { it / 2 } ?: dark.radiusPanel, frameGap = key(HcKeys.GAP) ?: dark.frameGap,
    fieldErrorFocus = key(HcKeys.ERROR_FOCUS)?.let(::kitColor), fieldErrorInactive = key(HcKeys.ERROR_INACTIVE)?.let(::kitColor),
    fieldWarningFocus = key(HcKeys.WARNING_FOCUS)?.let(::kitColor), fieldWarningInactive = key(HcKeys.WARNING_INACTIVE)?.let(::kitColor),
  )
}

private fun Color.rgb(): Int =
  ((red * 255).roundToInt() shl 16) or ((green * 255).roundToInt() shl 8) or (blue * 255).roundToInt()

/** The ten styles as Compose text styles, and the two with tabular figures for times and counts (spec 3.3). */
@Immutable
data class KitTextStyles(
  val title: TextStyle,
  val heading: TextStyle,
  val body: TextStyle,
  val bodyStrong: TextStyle,
  val secondary: TextStyle,
  val badge: TextStyle,
  val chat: TextStyle,
  val chatStrong: TextStyle,
  val code: TextStyle,
  val terminal: TextStyle,
  val bodyTnum: TextStyle,
  val secondaryTnum: TextStyle,
)

/** The line is the user's whole line, centred, not trimmed: the size of a row is reckoned from it. */
private val KIT_LINE = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

/** [type] in Compose, in the Appearance font's [sans] family and the editor's [mono] one. */
fun kitTextStyles(type: KitTypeSet, sans: FontFamily?, mono: FontFamily?): KitTextStyles {
  fun style(s: KitStyle) = TextStyle(
    fontFamily = if (s.mono) mono else sans, fontSize = s.size.sp, lineHeight = s.line.sp, fontWeight = FontWeight(s.weight),
    lineHeightStyle = KIT_LINE,
  )
  val body = style(type.body)
  val secondary = style(type.secondary)
  return KitTextStyles(
    title = style(type.title), heading = style(type.heading), body = body, bodyStrong = style(type.bodyStrong),
    secondary = secondary, badge = style(type.badge), chat = style(type.chat), chatStrong = style(type.chatStrong),
    code = style(type.code), terminal = style(type.terminal),
    bodyTnum = body.copy(fontFeatureSettings = "tnum"), secondaryTnum = secondary.copy(fontFeatureSettings = "tnum"),
  )
}

/** Everything the parts read, for one theme and one Appearance size: [colors], the [type] in px, the [text] styles and the [size]s. */
@Immutable
class KitValues(val mode: KitMode, val colors: KitColors, val type: KitTypeSet, val text: KitTextStyles, val size: KitSizes)

/** The kit of [mode] at [base], with the families [sans] and [mono] and the terminal at [terminal]. */
fun kitValues(mode: KitMode, base: Int = KIT_BASE, terminal: Int = base, sans: FontFamily? = null, mono: FontFamily? = null, hc: (String) -> Int? = { null }): KitValues {
  val type = kitType(base, terminal)
  val colors = when (mode) {
    KitMode.Light -> kitColors(dark = false)
    KitMode.Dark -> kitColors(dark = true)
    KitMode.HighContrast -> hcColors(hc)
  }
  return KitValues(mode, colors, type, kitTextStyles(type, sans, mono ?: FontFamily.Monospace), kitSize(type))
}

/** The kit of the surface. Without a [ProvideKit] above, the dark kit at 13, so a part drawn alone still draws. */
val LocalKit: ProvidableCompositionLocal<KitValues> = staticCompositionLocalOf { kitValues(KitMode.Dark) }

/** What the parts read: `Kit.colors.ink`, `Kit.type.body`, `Kit.size.row1`. */
object Kit {
  val colors: KitColors @Composable get() = LocalKit.current.colors
  val type: KitTextStyles @Composable get() = LocalKit.current.text
  val size: KitSizes @Composable get() = LocalKit.current.size
  val px: KitTypeSet @Composable get() = LocalKit.current.type
  val mode: KitMode @Composable get() = LocalKit.current.mode
}

/** The sizes of text the kit takes from the Appearance font: an odd value is not the user's. */
private val BASE_RANGE = 8..40

/** The Appearance size from Jewel's [fontSize], in whole px; [KIT_BASE] when it is not known. */
fun appearanceBase(fontSize: TextUnit): Int =
  if (fontSize.isSp) fontSize.value.roundToInt().takeIf { it in BASE_RANGE } ?: KIT_BASE else KIT_BASE

/** The id of the theme that is on, or null where there is no app (tests, pictures without one). */
private fun currentThemeId(): String? = runCatching {
  if (com.intellij.openapi.application.ApplicationManager.getApplication() == null) null
  else com.intellij.ide.ui.LafManager.getInstance().currentUIThemeLookAndFeel?.id
}.getOrNull()

/** The keys of [HcKeys] that are numbers, not colours. */
private val HC_NUMBER_KEYS = setOf(HcKeys.ARC, HcKeys.GAP)

/**
 * The value of a key of [HcKeys] in the theme that is on: a colour as `0xRRGGBB`, or a number. A colour is asked as
 * the platform's named colours are, which fall back to the theme's `*` default when the key itself is not set.
 */
private fun appKey(key: String): Int? {
  val name = HC_APP_KEYS[key] ?: key
  if (key in HC_NUMBER_KEYS) {
    return when (val value = runCatching { javax.swing.UIManager.get(name) }.getOrNull()) {
      is Number -> value.toInt()
      is String -> value.toIntOrNull()
      else -> null
    }
  }
  return runCatching { com.intellij.ui.JBColor.namedColorOrNull(name)?.rgb?.and(0xFFFFFF) }.getOrNull()
}

/**
 * Provides [LocalKit] for the theme that is on and the Appearance font, and [LocalPanelShowing] where no host did. [base] overrides the Appearance size and
 * [mode] the theme (pictures and tests). The theme's id is read once and again on each change of theme; the kit is
 * made again when the theme, the font or its size change.
 */
@Composable
fun ProvideKit(base: Int? = null, mode: KitMode? = null, content: @Composable () -> Unit) {
  val dark = JewelTheme.isDark
  // Made again when light and dark change; the listener follows the state that is read now.
  val themeIdState = remember(dark) { mutableStateOf(currentThemeId()) }
  var themeId by themeIdState
  DisposableEffect(themeIdState) {
    val app = com.intellij.openapi.application.ApplicationManager.getApplication()
    val connection = app?.messageBus?.connect()
    connection?.subscribe(com.intellij.ide.ui.LafManagerListener.TOPIC, com.intellij.ide.ui.LafManagerListener { themeId = currentThemeId() })
    onDispose { connection?.disconnect() }
  }
  val defaultStyle = JewelTheme.defaultTextStyle
  val editorStyle = JewelTheme.editorTextStyle
  val kitMode = mode ?: kitMode(themeId, dark)
  val kitBase = base ?: appearanceBase(defaultStyle.fontSize)
  val terminal = appearanceBase(editorStyle.fontSize)
  val values = remember(kitMode, kitBase, terminal, themeId, dark, defaultStyle.fontFamily, editorStyle.fontFamily) {
    kitValues(kitMode, kitBase, terminal, defaultStyle.fontFamily, editorStyle.fontFamily, ::appKey)
  }
  // A surface with no j3 host above it (tests, pictures) is showing; a host's own value is never shadowed.
  val panel = LocalPanelShowing.current ?: Showing
  CompositionLocalProvider(LocalKit provides values, LocalPanelShowing provides panel) { content() }
}
