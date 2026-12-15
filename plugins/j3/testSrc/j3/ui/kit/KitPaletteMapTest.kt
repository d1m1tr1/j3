package j3.ui.kit

import j3.ui.J3Palette
import j3.ui.Shade
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KitPaletteMapTest {
  /** The members of J3Palette, by their getters: a new shade shows up here and fails the test until it is mapped. */
  private val members: Set<String> = J3Palette::class.java.declaredMethods
    .filter { it.name.startsWith("get") && it.parameterCount == 0 && (it.returnType == Shade::class.java || List::class.java.isAssignableFrom(it.returnType)) }
    .map { it.name.removePrefix("get").replaceFirstChar(Char::lowercase) }.toSet()

  /** Spec 3.8, row by row, with the rulings (pullMerged, the project ramp): the token each shade becomes, by its Kotlin name. */
  private val spec: Map<String, String> = mapOf(
    "inlineCode" to "surfaceControl",
    "green" to "success",
    "red" to "danger",
    "amber" to "warning",
    "amberOnCode" to "warning",
    "stateGreen" to "success",
    "stateAmber" to "warning",
    "stateRed" to "danger",
    "claudeMarkGround" to "agentClaude",
    "claudeMarkInk" to "inkOnAgent",
    "codexMarkGround" to "agentCodex",
    "codexMarkInk" to "inkOnAgent",
    "antigravityMarkGround" to "agentAntigravity",
    "antigravityMarkInk" to "inkOnAgent",
    "plainMarkGround" to "agentReplay",
    "plainMarkInk" to "ink",
    "dim" to "inkMuted",
    "line" to "border",
    "panel" to "surfaceIsland",
    "hover" to "surfaceControl",
    "markGround" to "surfaceControl",
    "markText" to "ink",
    "window" to "surfaceFrame",
    "selection" to "selection",
    "soft" to "inkMuted",
    "onSelection" to "inkOnSelectionMuted",
    "pullMerged" to "prMerged",
    "pullMergedGround" to "surfaceControl",
    "pullOpenGround" to "surfaceControl",
    "warnLine" to "borderStrong",
    "warnGround" to "surfaceSunken",
    "warnMark" to "warning",
    "boxDim" to "inkMuted",
    "planGround" to "surfaceControl",
    "planText" to "ink",
    "planCard" to "surfaceSunken",
    "planLine" to "borderStrong",
    "askLine" to "borderStrong",
    "askGround" to "surfaceSunken",
    "strongLine" to "borderStrong",
    "focus" to "focusRing",
    "accent" to "accent",
    "onAccent" to "inkOnAccent",
    "link" to "link",
    "commentGround" to "surfaceSunken",
    "disabledText" to "inkSubtle",
    "text" to "ink",
    "needGround" to "surfaceSunken",
    "needLine" to "borderStrong",
    "needHead" to "warning",
    "needAge" to "inkMuted",
    "needText" to "ink",
    "liveGround" to "successSurface",
    "live" to "success",
    "ranFailed" to "danger",
    "ranRunning" to "warning",
    "quoteGround" to "surfaceSunken",
    "meter" to "accent",
    "quiet" to "inkMuted",
    "tick" to "success",
    "fileAdded" to "success",
    "fileModified" to "link",
    "fileIgnored" to "inkSubtle",
    "filesPanel" to "surfaceIsland",
    "filesPicked" to "selection",
    "goLetters" to "accentText",
    "kotlinLetters" to "accentText",
    "pythonLetters" to "accentText",
    "rustLetters" to "accentText",
    "rubyLetters" to "accentText",
    "phpLetters" to "accentText",
    "markVioletText" to "inkMuted",
    "talkMark" to "inkMuted",
    "surfaceSunken" to "surfaceSunken",
    "borderStrong" to "borderStrong",
  )

  private val removed = setOf("blue", "amberGround", "redGround", "faint", "boxShadow", "rowGround", "filesTest")

  private fun KitColor.kotlinName() = name.replaceFirstChar(Char::lowercase)

  @Test
  fun `every member of J3Palette is in the map, and nothing else`() {
    assertEquals(84, members.size, "J3Palette has 84 members today: $members")
    assertEquals(members, PALETTE_MAP.keys)
  }

  @Test
  fun `every row of spec 3_8 as ruled is in the map with its token`() {
    for ((shade, token) in spec) {
      val fate = PALETTE_MAP[shade]
      assertTrue(fate is PaletteFate.To, "$shade: $fate")
      assertEquals(token, (fate as PaletteFate.To).token.kotlinName(), shade)
    }
    assertEquals(removed, PALETTE_MAP.filterValues { it is PaletteFate.Removed }.keys)
    assertEquals(setOf("accentHover"), PALETTE_MAP.filterValues { it is PaletteFate.Derived }.keys)
    assertEquals(members, spec.keys + removed + "accentHover" + "projects")
  }

  @Test
  fun `the project dots become the eight project tokens in order, and the merged pull request its own token`() {
    assertEquals(PaletteFate.Ramp(listOf(KitColor.Project1, KitColor.Project2, KitColor.Project3, KitColor.Project4, KitColor.Project5, KitColor.Project6, KitColor.Project7, KitColor.Project8), step = 1), PALETTE_MAP["projects"])
    assertEquals(KitColor.PrMerged, (PALETTE_MAP["pullMerged"] as PaletteFate.To).token)
  }

  @Test
  fun `every step is one of spec section 7, and the shades of the thread list move in step 1`() {
    assertTrue(PALETTE_MAP.values.all { it.step in 1..11 })
    for (shade in listOf("stateGreen", "stateAmber", "stateRed", "blue", "projects", "pullMerged")) assertEquals(1, PALETTE_MAP[shade]!!.step, shade)
  }

  @Test
  fun `the old shades keep their values until their panels move`() {
    // Plan, Call 4: no panel is recoloured in this step.
    assertEquals(0x2E436E, J3Palette.selection.dark)
    assertEquals(0x3574F0, J3Palette.accent.dark)
  }
}
