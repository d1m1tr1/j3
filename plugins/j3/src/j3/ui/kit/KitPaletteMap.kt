package j3.ui.kit

/** What becomes of an old shade of j3 ([j3.ui.J3Palette]) in the kit, and the [step] of spec section 7 that moves its first user. */
sealed interface PaletteFate {
  val step: Int

  /** It becomes the kit's [token]. */
  data class To(val token: KitColor, override val step: Int, val note: String = "") : PaletteFate

  /** A list of shades that becomes a ramp of tokens, in order (the project marks). */
  data class Ramp(val tokens: List<KitColor>, override val step: Int) : PaletteFate

  /** It is worked out from a token in the kit, not a token itself. */
  data class Derived(val what: String, override val step: Int) : PaletteFate

  /** The kit has no colour for it, and the place that uses it changes as [why] says. */
  data class Removed(val why: String, override val step: Int) : PaletteFate
}

/**
 * Spec 3.8 with the lead's and the user's rulings: every member of [j3.ui.J3Palette] by name, in its order. The
 * project dots become `project-1` to `project-8`; the merged pull request's glyph `pr-merged`; a state word on a
 * selected row takes `ink` and its dot keeps its colour. A shade keeps its value until the step of its panel moves
 * that panel whole (plan, Call 4). Each step is the first step of spec section 7 whose panel uses the shade; a shade
 * that only other places use goes in step 11, the last.
 */
val PALETTE_MAP: Map<String, PaletteFate> = linkedMapOf(
  "inlineCode" to PaletteFate.To(KitColor.SurfaceControl, step = 3, "the screens' code ground"),
  "green" to PaletteFate.To(KitColor.Success, step = 3),
  "red" to PaletteFate.To(KitColor.Danger, step = 2),
  "amber" to PaletteFate.To(KitColor.Warning, step = 2),
  "amberOnCode" to PaletteFate.To(KitColor.Warning, step = 3, "light 4.8 on surfaceControl"),
  "stateGreen" to PaletteFate.To(KitColor.Success, step = 1, "on a selected row the word takes ink"),
  "stateAmber" to PaletteFate.To(KitColor.Warning, step = 1, "on a selected row the word takes ink"),
  "stateRed" to PaletteFate.To(KitColor.Danger, step = 1, "on a selected row the word takes ink"),
  "claudeMarkGround" to PaletteFate.To(KitColor.AgentClaude, step = 3, "the badge is a filled tile"),
  "claudeMarkInk" to PaletteFate.To(KitColor.InkOnAgent, step = 3),
  "codexMarkGround" to PaletteFate.To(KitColor.AgentCodex, step = 3),
  "codexMarkInk" to PaletteFate.To(KitColor.InkOnAgent, step = 3),
  "antigravityMarkGround" to PaletteFate.To(KitColor.AgentAntigravity, step = 3),
  "antigravityMarkInk" to PaletteFate.To(KitColor.InkOnAgent, step = 3),
  "plainMarkGround" to PaletteFate.To(KitColor.AgentReplay, step = 3, "any agent without a colour"),
  "plainMarkInk" to PaletteFate.To(KitColor.Ink, step = 3, "as Replay's letter"),
  "blue" to PaletteFate.Removed("unread is the heavier title; other blue words take accentText", step = 1),
  "dim" to PaletteFate.To(KitColor.InkMuted, step = 1, "times, counts, hints"),
  "line" to PaletteFate.To(KitColor.Border, step = 1),
  "panel" to PaletteFate.To(KitColor.SurfaceIsland, step = 2),
  "hover" to PaletteFate.To(KitColor.SurfaceControl, step = 1),
  "markGround" to PaletteFate.To(KitColor.SurfaceControl, step = 3, "the worktree mark becomes a chip"),
  "markText" to PaletteFate.To(KitColor.Ink, step = 3, "chips have no colour"),
  "window" to PaletteFate.To(KitColor.SurfaceFrame, step = 3),
  "selection" to PaletteFate.To(KitColor.Selection, step = 1),
  "soft" to PaletteFate.To(KitColor.InkMuted, step = 1),
  "onSelection" to PaletteFate.To(KitColor.InkOnSelectionMuted, step = 1),
  "pullMerged" to PaletteFate.To(KitColor.PrMerged, step = 1, "the merge glyph; the chip stays neutral"),
  "pullMergedGround" to PaletteFate.To(KitColor.SurfaceControl, step = 1, "chip"),
  "pullOpenGround" to PaletteFate.To(KitColor.SurfaceControl, step = 1, "chip"),
  "amberGround" to PaletteFate.Removed("the state is a word in warning, no tinted ground", step = 3),
  "warnLine" to PaletteFate.To(KitColor.BorderStrong, step = 3, "the no-git card is a card"),
  "warnGround" to PaletteFate.To(KitColor.SurfaceSunken, step = 3),
  "warnMark" to PaletteFate.To(KitColor.Warning, step = 3),
  "boxDim" to PaletteFate.To(KitColor.InkMuted, step = 3, "composer words on the frame"),
  "projects" to PaletteFate.Ramp(KitColor.projects, step = 1),
  "redGround" to PaletteFate.Removed("the state is a word in danger, no tinted ground", step = 1),
  "faint" to PaletteFate.Removed("a dot between words takes the colour of its line", step = 2),
  "planGround" to PaletteFate.To(KitColor.SurfaceControl, step = 3, "plan mode mark becomes a chip"),
  "planText" to PaletteFate.To(KitColor.Ink, step = 3),
  "planCard" to PaletteFate.To(KitColor.SurfaceSunken, step = 3, "plan card is a card"),
  "planLine" to PaletteFate.To(KitColor.BorderStrong, step = 3),
  "askLine" to PaletteFate.To(KitColor.BorderStrong, step = 3, "the request card; its head word in warning"),
  "askGround" to PaletteFate.To(KitColor.SurfaceSunken, step = 3),
  "strongLine" to PaletteFate.To(KitColor.BorderStrong, step = 3),
  "boxShadow" to PaletteFate.Removed("the composer is recessed and flat", step = 3),
  "focus" to PaletteFate.To(KitColor.FocusRing, step = 2),
  "accent" to PaletteFate.To(KitColor.Accent, step = 2),
  "onAccent" to PaletteFate.To(KitColor.InkOnAccent, step = 2),
  "link" to PaletteFate.To(KitColor.Link, step = 1),
  "commentGround" to PaletteFate.To(KitColor.SurfaceSunken, step = 3, "the diff comment box; its edge stays accent"),
  "disabledText" to PaletteFate.To(KitColor.InkSubtle, step = 2, "a disabled button"),
  "text" to PaletteFate.To(KitColor.Ink, step = 2),
  "accentHover" to PaletteFate.Derived("accentHover(accent): the accent 8 % darker (plan Ruling 3)", step = 9),
  "needGround" to PaletteFate.To(KitColor.SurfaceSunken, step = 2, "Details' needs-you card"),
  "needLine" to PaletteFate.To(KitColor.BorderStrong, step = 2),
  "needHead" to PaletteFate.To(KitColor.Warning, step = 2),
  "needAge" to PaletteFate.To(KitColor.InkMuted, step = 2),
  "needText" to PaletteFate.To(KitColor.Ink, step = 2),
  "rowGround" to PaletteFate.Removed("a running row is said by its word, not a ground", step = 2),
  "liveGround" to PaletteFate.To(KitColor.SuccessSurface, step = 2, "the live step in NOW"),
  "live" to PaletteFate.To(KitColor.Success, step = 2),
  "ranFailed" to PaletteFate.To(KitColor.Danger, step = 3),
  "ranRunning" to PaletteFate.To(KitColor.Warning, step = 2),
  "quoteGround" to PaletteFate.To(KitColor.SurfaceSunken, step = 3),
  "meter" to PaletteFate.To(KitColor.Accent, step = 2, "the usage card's bars"),
  "quiet" to PaletteFate.To(KitColor.InkMuted, step = 2),
  "tick" to PaletteFate.To(KitColor.Success, step = 9),
  "fileAdded" to PaletteFate.To(KitColor.Success, step = 7),
  "fileModified" to PaletteFate.To(KitColor.Link, step = 7, "as Files.png draws a changed file"),
  "fileIgnored" to PaletteFate.To(KitColor.InkSubtle, step = 7, "on the island only"),
  "filesPanel" to PaletteFate.To(KitColor.SurfaceIsland, step = 7, "Files is an island"),
  "filesPicked" to PaletteFate.To(KitColor.Selection, step = 7),
  "filesTest" to PaletteFate.Removed("a test file is not a state", step = 7),
  "goLetters" to PaletteFate.To(KitColor.AccentText, step = 7, "type is not a state: one colour"),
  "kotlinLetters" to PaletteFate.To(KitColor.AccentText, step = 7),
  "pythonLetters" to PaletteFate.To(KitColor.AccentText, step = 7),
  "rustLetters" to PaletteFate.To(KitColor.AccentText, step = 7),
  "rubyLetters" to PaletteFate.To(KitColor.AccentText, step = 7),
  "phpLetters" to PaletteFate.To(KitColor.AccentText, step = 7),
  "markVioletText" to PaletteFate.To(KitColor.InkMuted, step = 1, "the review mark; no token for it"),
  "talkMark" to PaletteFate.To(KitColor.InkMuted, step = 3),
  "surfaceSunken" to PaletteFate.To(KitColor.SurfaceSunken, step = 3),
  "borderStrong" to PaletteFate.To(KitColor.BorderStrong, step = 5),
)
