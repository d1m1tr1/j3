package j3.ui.details

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.threads.DocState
import j3.ui.ThreadNow
import j3.ui.WaitingLine
import j3.ui.kit.KitMode
import j3.ui.kit.KitValues
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import org.jetbrains.jewel.foundation.BorderColors
import org.jetbrains.jewel.foundation.DisabledAppearanceValues
import org.jetbrains.jewel.foundation.GlobalColors
import org.jetbrains.jewel.foundation.GlobalMetrics
import org.jetbrains.jewel.foundation.OutlineColors
import org.jetbrains.jewel.foundation.TextColors
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.foundation.theme.ThemeColorPalette
import org.jetbrains.jewel.foundation.theme.ThemeDefinition
import org.jetbrains.jewel.foundation.theme.ThemeIconData
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/** Draw the real Details window with sample data. The test does not start the IDE or a thread. */
@OptIn(ExperimentalTestApi::class)
class DetailsViewUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  private val commands = listOf(
    CommandRow("Test", "cd platform && ./bazel.cmd test //plugins/j3:j3-tests_test", null),
    CommandRow("Build", "cd platform && ./bazel.cmd build //plugins/j3:j3", null),
  )
  private val running = "until grep -q exit /private/tmp/build.log"
  private val folder = "~/XcodeProjects/j3"
  private val main = DetailsFacts(
    title = "working to 0.2.0", threadId = "t", started = true,
    workspace = Workspace(
      listOf(
        FactRow("Workspace", "Default", icon = STACK_ICON), FactRow("Project", "j3", dot = 1),
        FactRow("Place", "This checkout · main"), FactRow("Folder", folder, style = FactStyle.PATH),
      ),
      folder, commands, summary = "j3 · main",
    ),
    now = Now(
      "turn 65 · 14h 3m", null,
      listOf(
        AgentRow("build", "Build #10 remove project", "", "1h 12m", Tone.RUNNING, null),
        AgentRow("check", "Codex check", "", "", Tone.QUIET, null, check = true),
        AgentRow("design", "Research design system references", "", "", Tone.QUIET, null),
        AgentRow("review", "Codex check", "", "", Tone.QUIET, null, check = true),
      ),
      207, listOf("brainstorming"), "1 subagent running · 210 checks ended", earlier = "207 checks earlier in the thread", skillsCaption = "Used this turn", doing = ThreadNow.Running(running, null),
      waiting = WaitingLine("Running ", running),
    ),
    notes = NotesRow("1 decision · 83 open", "Notes kept by the agent", true),
    documents = List(42) { index ->
      val title = if (index == 0) "2026-12-14-design-system-references" else "Design review " + (42 - index)
      DocumentRow(title, "docs/review-$index.md", 65 - index, DocState.THERE)
    },
  )
  private val card = NeedsYou("p", "Run", "./gradlew test", "in the worktree", "2m", "allow", "reject", revision = 7)
  private val waiting = main.copy(needsYou = card, now = Now("turn 65 · 6m", null, emptyList(), 0, emptyList(), "turn 65 · 6m"))
  private val project = DetailsFacts(
    title = "Default · j3",
    space = SpaceFacts("Default", listOf(
      ProjectRow("/x/j3", "j3", 1, "3 threads", "", chosen = true),
      ProjectRow("/x/demo", "Demo", 2, "2 threads", ""),
    )),
    project = ProjectFacts(
      "j3", "/x/j3", folder, "3 threads", "1 working", listOf(RepoRow("j3", "main", false, false)), commands, canEdit = true,
    ),
  )

  private fun theme(kit: KitValues): ThemeDefinition {
    val c = kit.colors
    return ThemeDefinition(
      name = kit.mode.name, isDark = kit.mode == KitMode.Dark,
      globalColors = GlobalColors(
        BorderColors(c.border, c.focusRing, c.border),
        OutlineColors(c.focusRing, c.warning, c.danger, c.warning, c.danger),
        TextColors(c.ink, c.ink, c.inkSubtle, c.inkOnSelectionMuted, c.inkMuted, c.danger, c.warning),
        c.surfaceIsland, c.surfaceIsland,
      ),
      globalMetrics = GlobalMetrics(outlineWidth = 1.dp, rowHeight = kit.size.row1.dp),
      defaultTextStyle = kit.text.body, editorTextStyle = kit.text.code, consoleTextStyle = kit.text.terminal,
      contentColor = c.ink, colorPalette = ThemeColorPalette.Empty, iconData = ThemeIconData.Empty,
      disabledAppearanceValues = DisabledAppearanceValues(brightness = 33, contrast = -35, alpha = 100), isIslands = true,
    )
  }

  private fun ComposeUiTest.capture(name: String, width: Int) {
    waitForIdle()
    val panel = onNodeWithTag("details")
    assertEquals(width.dp, panel.getBoundsInRoot().let { it.right - it.left })
    if (System.getenv("J3_DETAILS_SHOTS") != "1") return
    val dir = Path.of(System.getenv("TEST_UNDECLARED_OUTPUTS_DIR") ?: "/tmp/j3-48-preview").resolve("details")
    Files.createDirectories(dir)
    val image = panel.captureToImage()
    assertEquals(width, image.width)
    assertEquals(680, image.height)
    val pixels = image.toPixelMap()
    val png = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_ARGB)
    val row = IntArray(image.width)
    for (y in 0 until image.height) {
      for (x in row.indices) row[x] = pixels[x, y].toArgb()
      png.setRGB(0, y, image.width, 1, row, 0, image.width)
    }
    assertTrue(ImageIO.write(png, "png", dir.resolve("$name.png").toFile()))
  }

  @Test
  fun lightDetails() = checkDetails(KitMode.Light)

  @Test
  fun darkDetails() = checkDetails(KitMode.Dark)

  private fun checkDetails(mode: KitMode) = runComposeUiTest {
    val answers = mutableListOf<Pair<NeedsYou, String>>()
    val picked = mutableListOf<String>()
    var notes = 0
    val copies = mutableListOf<String>()
    val jumps = mutableListOf<String>()
    var folded by mutableStateOf(emptySet<String>())
    var facts by mutableStateOf(main)
    var narrow by mutableStateOf(false)
    val actions = DetailsActions(
      toggle = { id -> folded = if (id.name in folded) folded - id.name else folded + id.name },
      answer = { request, choice -> answers += request to choice },
      copyText = { copies += it }, showInThread = { jumps += it },
      openNotes = { notes++ }, pickProject = { picked += it },
    )
    val prefix = mode.name.lowercase()
    setContent {
      key(facts.title, facts.needsYou, narrow) {
        val kit = kitValues(mode, base = if (narrow) 18 else 13)
        JewelTheme(theme(kit), swingCompatMode = false) {
          CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
            Box(Modifier.size(if (narrow) 240.dp else 320.dp, 680.dp).testTag("details")) {
              DetailsView(facts, folded, actions)
            }
          }
        }
      }
    }
    capture("$prefix-main", 320)
    val works = onNodeWithContentDescription("Works in, expanded")
    works.assertHasClickAction().requestFocus()
    works.performKeyInput { pressKey(Key.Enter) }
    onNodeWithContentDescription("Works in, collapsed, j3 · main").assertHasClickAction()
    onNodeWithContentDescription("Now, expanded").performClick()
    onNodeWithContentDescription("Now, collapsed, 1 subagent running · 210 checks ended").assertExists()
    onNodeWithContentDescription("Documents, 43, expanded").assertExists()
    capture("$prefix-folded", 320)
    onNodeWithContentDescription("Notes of this thread", substring = true).performScrollTo().performClick()
    runOnIdle { assertEquals(1, notes) }
    runOnIdle {
      folded = emptySet()
      narrow = true
    }
    capture("$prefix-narrow", 240)
    onNodeWithContentDescription("Works in, expanded").assertExists()
    onNodeWithContentDescription("Notes of this thread", substring = true).performScrollTo()
    val notesTitle = onNodeWithText("Notes of this thread", useUnmergedTree = true).getBoundsInRoot()
    capture("$prefix-notes-narrow", 240)
    assertTrue(notesTitle.right - notesTitle.left >= 60.dp, notesTitle.toString())
    runOnIdle { facts = waiting }
    capture("$prefix-waiting-narrow", 240)
    fun action(name: String) = onNode((hasContentDescription(name) or hasText(name)) and hasClickAction())
    val allow = action("Allow once")
    val deny = action("Deny")
    val a = allow.getBoundsInRoot()
    val b = deny.getBoundsInRoot()
    for (rect in listOf(a, b)) {
      assertTrue(rect.left >= 0.dp && rect.right <= 240.dp && rect.right > rect.left && rect.bottom > rect.top, rect.toString())
    }
    assertTrue(a.right <= b.left || a.bottom <= b.top, "$a and $b")
    allow.performClick()
    deny.performClick()
    runOnIdle {
      assertEquals(listOf(card to "allow", card to "reject"), answers)
      narrow = false
    }
    capture("$prefix-waiting", 320)
    onNodeWithText("turn 65 · 6m").assertExists()
    runOnIdle { facts = project }
    capture("$prefix-project", 320)
    onNodeWithContentDescription("Project, expanded").assertHasClickAction()
    onNode((hasContentDescription("Demo", substring = true) or hasText("Demo")) and hasClickAction()).performClick()
    runOnIdle { assertEquals(listOf("/x/demo"), picked) }
    runOnIdle { facts = project.copy(space = project.space!!.copy(name = "001")) }
    onNodeWithContentDescription("Workspace · 001, expanded").performClick()
    onNodeWithContentDescription("Add Project…").assertHasClickAction()
    onNodeWithContentDescription("All Workspaces…").assertHasClickAction()
    val samples = j3.dev.detailsSamples()
    val full = samples.first().facts
    val artifacts = j3.artifacts.artifactsOf(listOf(j3.artifacts.ArtifactFacts("t", "Review",
      pictures = listOf(j3.artifacts.FileFacts("screens/Details.png", "", 6)),
      documents = listOf(j3.artifacts.FileFacts("docs/plan.md", "Plan", 3)))))
    runOnIdle {
      facts = full.copy(workspace = null, needsYou = null, now = null, setup = null, artifacts = detailsArtifacts(artifacts))
      folded = emptySet()
    }
    capture("$prefix-history", 320)
    onNodeWithContentDescription("Snapshots, 3, expanded").assertExists()
    onNodeWithContentDescription("Artifacts, 2, expanded").assertExists()
    runOnIdle {
      facts = full.copy(workspace = null, needsYou = null)
      narrow = true
    }
    val check = onNodeWithContentDescription("Codex check, 3 findings", substring = true)
    check.requestFocus()
    val copy = onNodeWithContentDescription("Copy findings")
    copy.requestFocus()
    copy.performKeyInput { pressKey(Key.Enter) }
    runOnIdle {
      assertEquals(listOf("findings"), copies)
      assertTrue(jumps.isEmpty())
    }
    check.performClick()
    runOnIdle {
      assertEquals(listOf("c"), jumps)
      narrow = false
    }
    for (sample in samples) {
      runOnIdle {
        folded = sample.folded
        facts = sample.facts
      }
      capture("$prefix-sample-${sample.name}", 320)
    }
  }
}
