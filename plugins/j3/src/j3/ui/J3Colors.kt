package j3.ui

import com.intellij.ui.JBColor

/** One colour of j3 in both themes, as `0xRRGGBB`. */
data class Shade(val light: Int, val dark: Int) {
  /** The shade of the theme, opaque, as `0xAARRGGBB`. */
  fun argb(dark: Boolean): Long = 0xFF000000L or (if (dark) this.dark else light).toLong()
}

/**
 * The colours j3 names itself, with the values of the boards for the dark theme. A colour that the theme has is
 * taken from the theme where it is used; these are the ones it does not have.
 */
object J3Palette {
  /** The ground behind inline code in an agent message. */
  @Deprecated("Kit token surfaceControl (spec 3.8, #48); moves in step 3")
  val inlineCode = Shade(0xEBECF0, 0x2B2D30)

  /** Added lines, and a thread that works. */
  @Deprecated("Kit token success (spec 3.8, #48); moves in step 3")
  val green = Shade(0x2E7D32, 0x7EC482)

  /** Removed lines, a failure, and Stop. */
  @Deprecated("Kit token danger (spec 3.8, #48); moves in step 2")
  val red = Shade(0xC62828, 0xF08C8C)

  /** A thread that needs the user. */
  @Deprecated("Kit token warning (spec 3.8, #48); moves in step 2")
  val amber = Shade(0x9A6700, 0xF2C55C)

  /** The amber of a mark in code on the [inlineCode] ground: 4.5 to 1 at least in both themes. */
  @Deprecated("Kit token warning (spec 3.8, #48); moves in step 3")
  val amberOnCode = Shade(0x8A5A00, 0xF2C55C)

  /** The green of a state word on a row: 4.5 to 1 at least on the plain, hover and selection grounds. */
  @Deprecated("Kit token success (spec 3.8, #48); moves in step 1")
  val stateGreen = Shade(0x236B28, 0x7EC482)

  /** The amber of a state word on a row: same rule as [stateGreen]. */
  @Deprecated("Kit token warning (spec 3.8, #48); moves in step 1")
  val stateAmber = Shade(0x855600, 0xF2C55C)

  /** The red of a state word on a row: same rule as [stateGreen]. */
  @Deprecated("Kit token danger (spec 3.8, #48); moves in step 1")
  val stateRed = Shade(0xB02020, 0xF59A9A)

  /** The ground of the mark of Claude on the tab of a thread. Its letter is [claudeMarkInk]. */
  @Deprecated("Kit token agentClaude (spec 3.8, #48); moves in step 3")
  val claudeMarkGround = Shade(0xF6E3D2, 0x3A2A22)

  /** The letter of the mark of Claude: 3 to 1 at least on [claudeMarkGround]. */
  @Deprecated("Kit token inkOnAgent (spec 3.8, #48); moves in step 3")
  val claudeMarkInk = Shade(0x8A4A12, 0xE8A25C)

  /** The ground of the mark of Codex. Its letter is [codexMarkInk]. */
  @Deprecated("Kit token agentCodex (spec 3.8, #48); moves in step 3")
  val codexMarkGround = Shade(0xDCEBF6, 0x22303A)

  /** The letter of the mark of Codex: same rule as [claudeMarkInk]. */
  @Deprecated("Kit token inkOnAgent (spec 3.8, #48); moves in step 3")
  val codexMarkInk = Shade(0x1F5F8A, 0x8FC4E8)

  /** The ground of the mark of Antigravity. Its letter is [antigravityMarkInk]. */
  @Deprecated("Kit token agentAntigravity (spec 3.8, #48); moves in step 3")
  val antigravityMarkGround = Shade(0xF5DDEF, 0x3A2436)

  /** The letter of the mark of Antigravity: same rule as [claudeMarkInk]. */
  @Deprecated("Kit token inkOnAgent (spec 3.8, #48); moves in step 3")
  val antigravityMarkInk = Shade(0x8A2A6E, 0xD571B5)

  /** The ground of the mark of any other agent that has no colour of its own. Its letter is [plainMarkInk]. */
  @Deprecated("Kit token agentReplay (spec 3.8, #48); moves in step 3")
  val plainMarkGround = Shade(0xE6E7EA, 0x2B2D30)

  /** The letter of the plain mark: same rule as [claudeMarkInk]. */
  @Deprecated("Kit token ink (spec 3.8, #48); moves in step 3")
  val plainMarkInk = Shade(0x4A4D54, 0xB4B8BF)

  /** A finished turn that was not looked at. */
  @Deprecated("Removed in the kit: unread is the heavier title; other blue words take accentText (spec 3.8, #48); goes in step 1")
  val blue = Shade(0x2F5BD3, 0xA8C4FF)

  /** Text that is beside the point: counts, times, hints. */
  @Deprecated("Kit token inkMuted (spec 3.8, #48); moves in step 1")
  val dim = Shade(0x6C707E, 0x9DA0A8)

  /** The outline of a button and of a field. */
  @Deprecated("Kit token border (spec 3.8, #48); moves in step 1")
  val line = Shade(0xC9CCD6, 0x393B40)

  /** The ground of a raised part: the run widget. */
  @Deprecated("Kit token surfaceIsland (spec 3.8, #48); moves in step 2")
  val panel = Shade(0xFFFFFF, 0x1E1F22)

  /** The ground of a button of the title bar under the pointer. */
  @Deprecated("Kit token surfaceControl (spec 3.8, #48); moves in step 1")
  val hover = Shade(0xEBECF0, 0x2B2D30)

  /** The ground and the text of the `worktree` mark beside a branch. */
  @Deprecated("Kit token surfaceControl (spec 3.8, #48); moves in step 3")
  val markGround = Shade(0xDCE6FB, 0x25324D)
  @Deprecated("Kit token ink (spec 3.8, #48); moves in step 3")
  val markText = Shade(0x2F5BD3, 0xA8C4FF)

  /** The ground of the window, between its panels. */
  @Deprecated("Kit token surfaceFrame (spec 3.8, #48); moves in step 3")
  val window = Shade(0xF2F3F5, 0x131416)

  /** The ground of the row of the thread in front, and of what is picked in a list. */
  @Deprecated("Kit token selection (spec 3.8, #48); moves in step 1")
  val selection = Shade(0xD4E2FF, 0x2E436E)

  /** The second line of a row: quieter than the title, louder than [dim]. */
  @Deprecated("Kit token inkMuted (spec 3.8, #48); moves in step 1")
  val soft = Shade(0x5A5D6B, 0xB4B8BF)

  /** The second line of the row that is picked. */
  @Deprecated("Kit token inkOnSelectionMuted (spec 3.8, #48); moves in step 1")
  val onSelection = Shade(0x4A4D5A, 0xC4C8D0)

  /** The words of a merged pull request, and the ground of its chip. */
  @Deprecated("Kit token prMerged (spec 3.8, #48); moves in step 1")
  val pullMerged = Shade(0x6B3FC0, 0xC7B0FA)
  @Deprecated("Kit token surfaceControl (spec 3.8, #48); moves in step 1")
  val pullMergedGround = Shade(0xEDE3FD, 0x352A4D)

  /** The ground of the chip of an open pull request. */
  @Deprecated("Kit token surfaceControl (spec 3.8, #48); moves in step 1")
  val pullOpenGround = Shade(0xE3F2E5, 0x1F3326)

  /** The ground of the mark of a thread that needs the user; its text is [amber]. */
  @Deprecated("Removed in the kit: the state is a word in warning, no tinted ground (spec 3.8, #48); goes in step 3")
  val amberGround = Shade(0xFBEFD0, 0x4A3D1C)

  /** The line about a folder without git: its outline, its ground, its mark (the board `Plain`). */
  @Deprecated("Kit token borderStrong (spec 3.8, #48); moves in step 3")
  val warnLine = Shade(0xE0C46C, 0x5E4D2A)
  @Deprecated("Kit token surfaceSunken (spec 3.8, #48); moves in step 3")
  val warnGround = Shade(0xFDF6E3, 0x2D2718)
  @Deprecated("Kit token warning (spec 3.8, #48); moves in step 3")
  val warnMark = Shade(0x9A6700, 0xE0A84E)

  /** Dim words in the box of the composer (`in`, `on`, `· no git…`): [dim] is too light on the box's ground in the light theme. */
  @Deprecated("Kit token inkMuted (spec 3.8, #48); moves in step 3")
  val boxDim = Shade(0x5E6270, 0x9DA0A8)

  /** The colours of the dots of the projects. A project has one of them, by its name: see [projectColor]. */
  @Deprecated("Kit tokens project1 to project8 (spec 3.8 as ruled, #48); moves in step 1")
  val projects = listOf(
    Shade(0x2E7D32, 0x7EC482), Shade(0x9A6700, 0xF2C55C), Shade(0x2F5BD3, 0xA8C4FF), Shade(0xC62828, 0xF08C8C),
    Shade(0x6B4FBB, 0xC7B0FA), Shade(0xB5651D, 0xE8A25C), Shade(0x1F7A8C, 0x7FC8D6), Shade(0xA83279, 0xE39AC4),
  )

  /** The ground of the mark of a thread that failed or met a limit; its text is [red]. */
  @Deprecated("Removed in the kit: the state is a word in danger, no tinted ground (spec 3.8, #48); goes in step 1")
  val redGround = Shade(0xFBE0E0, 0x4D2A2C)

  /** The dot between two parts of a line: quieter than [dim]. */
  @Deprecated("Removed in the kit: a dot between words takes the colour of its line (spec 3.8, #48); goes in step 2")
  val faint = Shade(0xA8ADBD, 0x6F737A)

  /** The ground and the text of the mark of plan mode, and the ground of the switch while Plan is on. */
  @Deprecated("Kit token surfaceControl (spec 3.8, #48); moves in step 3")
  val planGround = Shade(0xEBE3FB, 0x2D2640)
  @Deprecated("Kit token ink (spec 3.8, #48); moves in step 3")
  val planText = Shade(0x6B4FBB, 0xC7B0FA)

  /** The ground and the outline of the card of a plan, as the board `Plan` draws them in the dark theme. The light ones are j3's own: no board draws them. */
  @Deprecated("Kit token surfaceSunken (spec 3.8, #48); moves in step 3")
  val planCard = Shade(0xF6F2FD, 0x1F1C29)
  @Deprecated("Kit token borderStrong (spec 3.8, #48); moves in step 3")
  val planLine = Shade(0xCFC2F0, 0x4A3F6B)

  /** The outline and the ground of the card of a request that waits for the user. */
  @Deprecated("Kit token borderStrong (spec 3.8, #48); moves in step 3")
  val askLine = Shade(0xE0C46C, 0x6B5A2A)
  @Deprecated("Kit token surfaceSunken (spec 3.8, #48); moves in step 3")
  val askGround = Shade(0xFDF8E7, 0x26241E)

  /** A stronger outline: of a button that is not the main one, and of a row drawn in dashes. */
  @Deprecated("Kit token borderStrong (spec 3.8, #48); moves in step 3")
  val strongLine = Shade(0xB4B8BF, 0x4E5157)

  /** The colour of the composer's soft shadow in the light theme, drawn at a low alpha. */
  @Deprecated("Removed in the kit: the composer is recessed and flat (spec 3.8, #48); goes in step 3")
  val boxShadow = Shade(0x000000, 0x000000)

  /** The ring of the control that has the keyboard focus, and the line of the commit box while its message has it. */
  @Deprecated("Kit token focusRing (spec 3.8, #48); moves in step 2")
  val focus = Shade(0x3574F0, 0x3574F0)

  /** The main button: its ground, and its text. */
  @Deprecated("Kit token accent (spec 3.8, #48); moves in step 2")
  val accent = Shade(0x3574F0, 0x3574F0)
  @Deprecated("Kit token inkOnAccent (spec 3.8, #48); moves in step 2")
  val onAccent = Shade(0xFFFFFF, 0xFFFFFF)

  /** A link. */
  @Deprecated("Kit token link (spec 3.8, #48); moves in step 1")
  val link = Shade(0x2F5BD3, 0x6B9BFA)

  /** The ground of the box of a comment in a diff; its outline is [accent]. */
  @Deprecated("Kit token surfaceSunken (spec 3.8, #48); moves in step 3")
  val commentGround = Shade(0xEAF1FE, 0x1A2233)

  /** The words of a button that is disabled: dimmer than a label, and readable on the panel and in the box of a comment. */
  @Deprecated("Kit token inkSubtle (spec 3.8, #48); moves in step 2")
  val disabledText = Shade(0x666A78, 0x868A91)

  /** The words of a panel. */
  @Deprecated("Kit token ink (spec 3.8, #48); moves in step 2")
  val text = Shade(0x000000, 0xDFE1E5)

  /** The ground of the main button under the pointer. */
  @Deprecated("Derived in the kit: accentHover(accent) (spec 3.8, #48); moves in step 9")
  val accentHover = Shade(0x2E66D4, 0x2E66D4)

  /**
   * The card of a request in the Details window, and its line about setup files: the ground, the outline, the
   * heading, the age and the names, and the sentence.
   */
  @Deprecated("Kit token surfaceSunken (spec 3.8, #48); moves in step 2")
  val needGround = Shade(0xFBF1D3, 0x332B17)
  @Deprecated("Kit token borderStrong (spec 3.8, #48); moves in step 2")
  val needLine = Shade(0xE0C46C, 0x6B5A26)
  @Deprecated("Kit token warning (spec 3.8, #48); moves in step 2")
  val needHead = Shade(0x7A5200, 0xF2C55C)
  @Deprecated("Kit token inkMuted (spec 3.8, #48); moves in step 2")
  val needAge = Shade(0x6E5A14, 0xC9B37A)
  @Deprecated("Kit token ink (spec 3.8, #48); moves in step 2")
  val needText = Shade(0x5A4500, 0xF2DFA6)

  /** The ground of a row that runs. */
  @Deprecated("Removed in the kit: a running row is said by its word, not a ground (spec 3.8, #48); goes in step 2")
  val rowGround = Shade(0xF7F8FA, 0x26282C)

  /** The ground of a quiet row that runs (board `Panels`, 3): a trace of [live]. */
  @Deprecated("Kit token successSurface (spec 3.8, #48); moves in step 2")
  val liveGround = Shade(0xEEF6F0, 0x263329)

  /** Something that runs: its dot, and its word. */
  @Deprecated("Kit token success (spec 3.8, #48); moves in step 2")
  val live = Shade(0x2E7D32, 0x5FAD65)

  /**
   * The card of a declared command the agent ran, as its board draws it: one that ended well is [live]; these are
   * one that failed, and one that still runs (also the mark of a command that has said nothing for a while).
   */
  @Deprecated("Kit token danger (spec 3.8, #48); moves in step 3")
  val ranFailed = Shade(0xC62828, 0xE06C6C)
  @Deprecated("Kit token warning (spec 3.8, #48); moves in step 2")
  val ranRunning = Shade(0x9A6700, 0xE0A84A)

  /** The ground of a piece of another thread that waits in a message box as a quoted block. */
  @Deprecated("Kit token surfaceSunken (spec 3.8, #48); moves in step 3")
  val quoteGround = Shade(0xF2F3F5, 0x26282B)

  /** The filled part of the bar of the context. */
  @Deprecated("Kit token accent (spec 3.8, #48); moves in step 2")
  val meter = Shade(0x4A6FA5, 0x6F8FBF)

  /** A count beside a head, the line of a folded block, and the foot of a window. */
  @Deprecated("Kit token inkMuted (spec 3.8, #48); moves in step 2")
  val quiet = Shade(0x6C707E, 0x868A91)

  /** The tick of a changed file that was viewed. */
  @Deprecated("Kit token success (spec 3.8, #48); moves in step 9")
  val tick = Shade(0x3F7D4E, 0x7FB08A)

  /** The name of a file in the tree of Files, by what git says of it: added, modified, ignored. */
  @Deprecated("Kit token success (spec 3.8, #48); moves in step 7")
  val fileAdded = Shade(0x2E7D32, 0x7EC482)
  @Deprecated("Kit token link (spec 3.8, #48); moves in step 7")
  val fileModified = Shade(0x2F5BD3, 0x6E9EF2)
  @Deprecated("Kit token inkSubtle (spec 3.8, #48); moves in step 7")
  val fileIgnored = Shade(0x8C8F99, 0x8B8E95)

  /** The grounds of the tree of Files (board `Files`): the panel, the picked row, and a file of tests. */
  @Deprecated("Kit token surfaceIsland (spec 3.8, #48); moves in step 7")
  val filesPanel = Shade(0xF7F8FA, 0x2B2D30)
  @Deprecated("Kit token selection (spec 3.8, #48); moves in step 7")
  val filesPicked = Shade(0xD6E2FA, 0x43454A)
  @Deprecated("Removed in the kit: a test file is not a state (spec 3.8, #48); goes in step 7")
  val filesTest = Shade(0xEDF6EE, 0x2B392F)

  /** The letters of a type that the icon set has no picture of: Go and Kotlin as the board draws them, and four more. */
  @Deprecated("Kit token accentText (spec 3.8, #48); moves in step 7")
  val goLetters = Shade(0x1E88A8, 0x5FC3DE)
  @Deprecated("Kit token accentText (spec 3.8, #48); moves in step 7")
  val kotlinLetters = Shade(0x7B4FD6, 0xB196F5)
  @Deprecated("Kit token accentText (spec 3.8, #48); moves in step 7")
  val pythonLetters = Shade(0x255EA0, 0x8CC0F5)
  @Deprecated("Kit token accentText (spec 3.8, #48); moves in step 7")
  val rustLetters = Shade(0xA33F15, 0xF2A878)
  @Deprecated("Kit token accentText (spec 3.8, #48); moves in step 7")
  val rubyLetters = Shade(0xB0242A, 0xF59A9A)
  @Deprecated("Kit token accentText (spec 3.8, #48); moves in step 7")
  val phpLetters = Shade(0x50559E, 0xB0B4F5)

  /** The violet of a review mark and of a message to another thread. */
  @Deprecated("Kit token inkMuted (spec 3.8, #48); moves in step 1")
  val markVioletText = Shade(0x5B3FA8, 0xC3A8FA)

  /** The link mark of threads that messaged each other, and the arrows of a message from another thread (board `Talk`). */
  @Deprecated("Kit token inkMuted (spec 3.8, #48); moves in step 3")
  val talkMark = Shade(0x7B4FC4, 0xA571E6)

  /** The design system's `surface-sunken`: a secondary area inside an island, such as the first message on a start card. */
  @Deprecated("Kit token surfaceSunken (spec 3.8, #48); moves in step 3")
  val surfaceSunken = Shade(0xF7F8FA, 0x191A1C)

  /** The design system's `border-strong`: the edges of controls and of settings cards. */
  @Deprecated("Kit token borderStrong (spec 3.8, #48); moves in step 5")
  val borderStrong = Shade(0xC9CCD3, 0x4F5156)
}

/**
 * [J3Palette] for Swing: each colour follows the theme by itself. A colour that the theme has a key for is read from
 * the theme, so j3 and the theme never disagree; the shade of [J3Palette] is what a theme without the key gets.
 */
object J3Colors {
  private fun of(shade: Shade) = JBColor(shade.light, shade.dark)
  private fun themed(key: String, shade: Shade): JBColor = JBColor.namedColor(key, of(shade))

  @Deprecated("KitSwing.color of the token of J3Palette.green (spec 3.8, #48); moves in step 3")
  val green: JBColor = of(J3Palette.green)
  @Deprecated("KitSwing.color of the token of J3Palette.red (spec 3.8, #48); moves in step 2")
  val red: JBColor = of(J3Palette.red)
  @Deprecated("KitSwing.color of the token of J3Palette.amber (spec 3.8, #48); moves in step 2")
  val amber: JBColor = of(J3Palette.amber)
  @Deprecated("Removed in the kit, as J3Palette.blue: unread is the heavier title, other blue words take KitSwing.color(KitColor.AccentText) (spec 3.8, #48); goes in step 1")
  val blue: JBColor = of(J3Palette.blue)
  @Deprecated("KitSwing.color of the token of J3Palette.dim (spec 3.8, #48); moves in step 1")
  val dim: JBColor = themed(ThemeKeys.DIM, J3Palette.dim)
  @Deprecated("KitSwing.color of the token of J3Palette.line (spec 3.8, #48); moves in step 1")
  val line: JBColor = themed(ThemeKeys.LINE, J3Palette.line)
  @Deprecated("KitSwing.color of the token of J3Palette.panel (spec 3.8, #48); moves in step 2")
  val panel: JBColor = themed(ThemeKeys.PANEL, J3Palette.panel)
  @Deprecated("KitSwing.color of the token of J3Palette.hover (spec 3.8, #48); moves in step 1")
  val hover: JBColor = themed(ThemeKeys.HOVER, J3Palette.hover)
  @Deprecated("KitSwing.color of the token of J3Palette.selection (spec 3.8, #48); moves in step 1")
  val selection: JBColor = themed(ThemeKeys.SELECTION, J3Palette.selection)
  @Deprecated("KitSwing.color of the token of J3Palette.window (spec 3.8, #48); moves in step 3")
  val window: JBColor = themed(ThemeKeys.WINDOW, J3Palette.window)
  @Deprecated("KitSwing.color of the token of J3Palette.markGround (spec 3.8, #48); moves in step 3")
  val markGround: JBColor = of(J3Palette.markGround)
  @Deprecated("KitSwing.color of the token of J3Palette.markText (spec 3.8, #48); moves in step 3")
  val markText: JBColor = of(J3Palette.markText)
  @Deprecated("KitSwing.color of the token of J3Palette.tick (spec 3.8, #48); moves in step 9")
  val tick: JBColor = of(J3Palette.tick)
  @Deprecated("KitSwing.color of the token of J3Palette.soft (spec 3.8, #48); moves in step 1")
  val soft: JBColor = of(J3Palette.soft)
  @Deprecated("KitSwing.color of the token of J3Palette.text (spec 3.8, #48); moves in step 2")
  val text: JBColor = of(J3Palette.text)
  @Deprecated("KitSwing.color of the token of J3Palette.focus (spec 3.8, #48); moves in step 2")
  val focus: JBColor = of(J3Palette.focus)
  @Deprecated("KitSwing.color of the token of J3Palette.boxDim (spec 3.8, #48); moves in step 3")
  val boxDim: JBColor = of(J3Palette.boxDim)
  @Deprecated("KitSwing.color of the token of J3Palette.strongLine (spec 3.8, #48); moves in step 3")
  val strongLine: JBColor = of(J3Palette.strongLine)
  @Deprecated("KitSwing.color of the token of J3Palette.accent (spec 3.8, #48); moves in step 2")
  val accent: JBColor = of(J3Palette.accent)
  @Deprecated("KitSwing.color of the token of J3Palette.onAccent (spec 3.8, #48); moves in step 2")
  val onAccent: JBColor = of(J3Palette.onAccent)
  @Deprecated("KitSwing.color of the token of J3Palette.commentGround (spec 3.8, #48); moves in step 3")
  val commentGround: JBColor = of(J3Palette.commentGround)
  @Deprecated("KitSwing.color of the token of J3Palette.fileAdded (spec 3.8, #48); moves in step 7")
  val fileAdded: JBColor = of(J3Palette.fileAdded)
  @Deprecated("KitSwing.color of the token of J3Palette.fileModified (spec 3.8, #48); moves in step 7")
  val fileModified: JBColor = of(J3Palette.fileModified)
  @Deprecated("KitSwing.color of the token of J3Palette.fileIgnored (spec 3.8, #48); moves in step 7")
  val fileIgnored: JBColor = of(J3Palette.fileIgnored)

  /** The filled part of the bar of the viewed files: the colour of a link. */
  @Deprecated("KitSwing.color of the token of J3Palette.link (spec 3.8, #48); moves in step 1")
  val viewedBar: JBColor = of(J3Palette.link)
}

/** The theme's keys for the colours of [J3Palette] that a theme has. */
@Deprecated("The kit bypasses theme keys: Kit.colors and KitSwing (spec 3.6, #48); goes with themeColor in step 11")
object ThemeKeys {
  const val DIM = "Label.infoForeground"
  const val LINE = "Borders.color"
  const val PANEL = "Panel.background"
  const val HOVER = "ActionButton.hoverBackground"
  const val SELECTION = "List.selectionBackground"
  const val WINDOW = "MainWindow.background"
}
