package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import j3.ui.LocalShown
import j3.ui.RowFact
import j3.ui.Shown
import j3.ui.contrast

/** The gallery's own sizes: half of Kit.png (720), its padding and the gaps of its frames, its grid's name column. */
const val GALLERY_W = 720
const val GALLERY_PAD = KitSpace.s6
const val GALLERY_FRAME_GAP = KitSpace.s8
const val GALLERY_NAME_W = 104
const val GALLERY_SWATCH = 28

/** The line icons the gallery draws with (16 px drawings, as Kit.png's). */
object GalleryIcons {
  val plus = listOf("M8 3.5v9M3.5 8h9")
  val search = listOf("M7 2.5a4.5 4.5 0 1 0 0 9a4.5 4.5 0 1 0 0-9", "M10.3 10.3L13.5 13.5")
  val folder = listOf("M2.5 4.5h4l1.5 1.5h5.5v7h-11z")
  val layers = listOf("M8 2.5l5.5 3L8 8.5 2.5 5.5z", "M2.5 8.5L8 11.5l5.5-3", "M2.5 11L8 14l5.5-3")
  val talk = listOf("M3 4h10v7H7l-3 2.5V11H3z")
  val pr = listOf("M4.5 2v12", "M11.5 14V6.5a2 2 0 0 0-2-2H7.5")
  val more = listOf("M4 8h.1M8 8h.1M12 8h.1")
  val copy = listOf("M5.5 5.5h7.5v7.5H5.5z", "M3 10.5v-7.5h7.5")
  val trash = listOf("M3 4.5h10M6.5 4.5V3h3v1.5M4.5 4.5l.6 9h5.8l.6-9")
  val rename = listOf("M2.5 5h7M2.5 8h7M2.5 11h4M12 3.5v9M10.5 3.5h3M10.5 12.5h3")
  val file = listOf("M4 2.5h5l3 3v8H4z", "M9 2.5v3h3")
  val empty = listOf("M2.5 4.5h11v8h-11z", "M2.5 7h11")
}

/** A frame of the gallery: its title and note, then its islands. */
@Composable
private fun GalleryFrame(title: String, note: String, content: @Composable () -> Unit) {
  val colors = Kit.colors
  Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s3)) {
    Column {
      BasicText(title, style = Kit.type.title.copy(color = colors.ink))
      BasicText(note, Modifier.padding(top = KitSpace.dp.s1), style = Kit.type.secondary.copy(color = colors.inkMuted))
    }
    content()
  }
}

/** An island of the gallery, its body padded as Kit.png's (0 s4 s4). */
@Composable
private fun GalleryIsland(title: String, aside: String, body: @Composable () -> Unit) {
  Island(title, Modifier.fillMaxWidth(), aside = aside) {
    Column(Modifier.padding(start = KitSpace.dp.s1, end = KitSpace.dp.s1, bottom = KitSpace.dp.s1), verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) { body() }
  }
}

@Composable
private fun Label(text: String) = SectionLabel(text)

@Composable
private fun Swatches(names: List<Pair<String, Color?>>) {
  val colors = Kit.colors
  Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1)) {
    names.chunked(3).forEach { row ->
      Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s3)) {
        for ((name, color) in row) {
          Row(Modifier.width(((GALLERY_W - 2 * GALLERY_PAD - 4 * KitSpace.s3) / 3).dp), horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(GALLERY_SWATCH.dp).clip(RoundedCornerShape(KitRadius.dp.control)).background(color ?: Color.Transparent).border(1.dp, colors.border, RoundedCornerShape(KitRadius.dp.control)))
            Column {
              BasicText(name, style = Kit.type.secondary.copy(color = colors.ink), maxLines = 1)
              val hex = color?.let { "#%06X".format(it.kitRgb()) } ?: "none"
              BasicText(hex, style = Kit.type.badge.copy(color = colors.inkMuted, fontFamily = Kit.type.code.fontFamily), maxLines = 1)
            }
          }
        }
      }
    }
  }
}

/** Frame 1 of Kit.png: the tokens of the theme that is on. */
@Composable
fun GalleryTokens() {
  val c = Kit.colors
  val island = c.surfaceIsland.kitRgb()
  GalleryFrame("1 · Tokens", "The user's tokens in the kit, the values of the theme that is on. Numbers after an ink are its contrast on surface-island.") {
    GalleryIsland("Colour", "surfaces · borders · action · state") {
      Label("Surfaces and borders")
      Swatches(listOf("surface-frame" to c.surfaceFrame, "surface-island" to c.surfaceIsland, "surface-sunken" to c.surfaceSunken, "surface-control" to c.surfaceControl, "border" to c.border, "border-strong" to c.borderStrong))
      Label("Action, selection, focus")
      Swatches(listOf("accent" to c.accent, "accent-text" to c.accentText, "link" to c.link, "selection" to c.selection, "selection-quiet" to c.selectionQuiet, "focus-ring" to c.focusRing))
      Label("State")
      Swatches(listOf("success" to c.success, "warning" to c.warning, "danger" to c.danger, "success-surface" to c.successSurface, "diff-added" to c.diffAdded, "diff-removed" to c.diffRemoved))
      Label("Git log")
      Swatches(listOf("git-lane-1" to c.gitLane1, "git-lane-2" to c.gitLane2, "repo-tag-1" to c.repoTag1, "repo-tag-2" to c.repoTag2))
      Label("Inks")
      for ((name, ink) in listOf("ink" to c.ink, "ink-muted" to c.inkMuted, "ink-subtle" to c.inkSubtle, "accent-text" to c.accentText, "link" to c.link)) {
        Row(Modifier.fillMaxWidth()) {
          BasicText(name, Modifier.weight(1f), style = Kit.type.body.copy(color = ink))
          BasicText("#%06X · %.1f".format(java.util.Locale.US, ink.kitRgb(), contrast(ink.kitRgb(), island)), style = Kit.type.secondary.copy(color = c.inkMuted))
        }
      }
      Label("On selection and accent")
      Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(KitRadius.dp.card)).background(c.selection).padding(horizontal = KitSpace.dp.s2, vertical = KitSpace.dp.s1)) {
        BasicText("ink · ", style = Kit.type.body.copy(color = c.ink))
        BasicText("ink-on-selection-muted", Modifier.weight(1f), style = Kit.type.body.copy(color = c.inkOnSelectionMuted))
        BasicText("%.1f".format(java.util.Locale.US, contrast(c.inkOnSelectionMuted.kitRgb(), c.selection.kitRgb())), style = Kit.type.secondary.copy(color = c.inkOnSelectionMuted))
      }
      Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(KitRadius.dp.control)).background(c.accent).padding(horizontal = KitSpace.dp.s2, vertical = KitSpace.dp.s1)) {
        BasicText("ink-on-accent", Modifier.weight(1f), style = Kit.type.bodyStrong.copy(color = c.inkOnAccent))
        BasicText("%.2f · flagged".format(java.util.Locale.US, contrast(c.inkOnAccent.kitRgb(), c.accent.kitRgb())), style = Kit.type.secondary.copy(color = c.inkOnAccent))
      }
      Label("Agents · one identity colour each, only as the badge")
      GALLERY_AGENTS.chunked(4).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s3)) {
          for ((id, name) in row) {
            Row(Modifier.width(((GALLERY_W - 2 * GALLERY_PAD - 5 * KitSpace.s3) / 4).dp), horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically) {
              AgentBadge(id, name)
              Column {
                BasicText("agent-$id", style = Kit.type.secondary.copy(color = c.ink), maxLines = 1)
                BasicText("#%06X".format(badgeLook(id, c).ground.kitRgb()), style = Kit.type.badge.copy(color = c.inkMuted, fontFamily = Kit.type.code.fontFamily))
              }
            }
          }
        }
      }
    }
    GalleryIsland("New tokens", "the user's rulings of 2026-12-14") {
      Swatches(c.projects.mapIndexed { index, color -> "project-${index + 1}" to color } + listOf("pr-merged" to c.prMerged, "diff-removed" to c.diffRemoved))
    }
    GalleryIsland("Type", "steps from the Appearance font (${Kit.px.body.size})") {
      val t = Kit.type
      val px = Kit.px
      for ((name, style, size, sample) in listOf(
        GalleryType("title", t.title, px.title, "Open decisions for the user"), GalleryType("heading", t.heading, px.heading, "Agents"),
        GalleryType("body", t.body, px.body, "Running until grep · 5m"), GalleryType("body-strong", t.bodyStrong, px.bodyStrong, "working to 0.2.0"),
        GalleryType("secondary", t.secondary, px.secondary, "Running until grep · 5m"), GalleryType("badge", t.badge, px.badge, "brainstorming"),
        GalleryType("chat", t.chat, px.chat, "That's why it feels unpolished: nothing is wrong on its own."),
        GalleryType("chat-strong", t.chatStrong, px.chatStrong, "The proposal, built from Islands"), GalleryType("code", t.code, px.code, "./bazel.cmd test //plugins/j3"),
        GalleryType("terminal", t.terminal, px.terminal, "\$ git log --oneline -3"),
      )) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          BasicText(name, Modifier.width(GALLERY_NAME_W.dp - KitSpace.dp.s1), style = t.secondary.copy(color = c.inkMuted))
          BasicText("${size.size}/${size.line} · ${size.weight}${if (size.mono) " mono" else ""}", Modifier.width(GALLERY_NAME_W.dp + KitSpace.dp.s1), style = t.secondary.copy(color = c.inkSubtle))
          BasicText(sample, style = style.copy(color = c.ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
      }
    }
    GalleryIsland("Space, shape, size", "the eight steps, four radii, one shadow") {
      Label("Spacing")
      Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s4), verticalAlignment = Alignment.Bottom) {
        for ((name, px) in listOf("0.5" to KitSpace.s0_5, "1" to KitSpace.s1, "1.5" to KitSpace.s1_5, "2" to KitSpace.s2, "3" to KitSpace.s3, "4" to KitSpace.s4, "6" to KitSpace.s6, "8" to KitSpace.s8)) {
          Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1)) {
            Box(Modifier.size(px.dp, maxOf(px, KitSpace.s1).dp).background(c.selection).border(1.dp, c.accent))
            BasicText("$name · ${px}px", style = Kit.type.secondary.copy(color = c.inkMuted))
          }
        }
      }
      Label("Radii · shadow")
      Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s3)) {
        for ((name, px) in listOf("control" to KitRadius.control, "card" to KitRadius.card, "popup" to KitRadius.popup, "panel" to KitRadius.panel)) {
          Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1)) {
            Box(Modifier.size((KitSpace.s8 + KitSpace.s6).dp, (KitSpace.s8 + KitSpace.s1).dp).clip(RoundedCornerShape(px.dp)).background(c.surfaceControl).border(1.dp, c.borderStrong, RoundedCornerShape(px.dp)))
            BasicText("$name · ${px}px", style = Kit.type.secondary.copy(color = c.inkMuted))
          }
        }
        Popover(Modifier.padding(start = KitSpace.dp.s6)) {
          Column {
            BasicText("shadow-popup", style = Kit.type.secondary.copy(color = c.ink))
            val shadow = c.shadow
            BasicText(if (shadow == null) "none: an edge only" else "0 ${shadow.y}px ${shadow.blur}px #%06X at ${shadow.alphaPercent}%%".format(shadow.rgb), style = Kit.type.badge.copy(color = c.inkMuted, fontFamily = Kit.type.code.fontFamily))
          }
        }
      }
      Label("Sizes")
      val s = Kit.size
      Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s4), verticalAlignment = Alignment.Bottom) {
        for ((name, px) in listOf("row-1" to s.row1, "row-2" to s.row2, "control-h" to s.controlH, "header-h" to s.headerH, "icon" to s.icon)) {
          Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1)) {
            Box(Modifier.size(if (px > s.icon) (KitSpace.s8 + KitSpace.s6).dp else px.dp, px.dp).border(1.dp, c.borderStrong))
            BasicText("$name · $px", style = Kit.type.secondary.copy(color = c.inkMuted))
          }
        }
        Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1)) {
          Box(Modifier.size(s.dot.dp).clip(CircleShape).background(c.inkSubtle))
          BasicText("dot · ${s.dot}", style = Kit.type.secondary.copy(color = c.inkMuted))
        }
      }
    }
  }
}

private data class GalleryType(val name: String, val style: androidx.compose.ui.text.TextStyle, val size: KitStyle, val sample: String)

/** The agents of Kit.png's row, by id and name. */
val GALLERY_AGENTS = listOf(
  "claude" to "Claude Code", "codex" to "Codex", "opencode" to "OpenCode", "gemini" to "Gemini CLI", "copilot" to "GitHub Copilot CLI",
  "grok" to "Grok Build", "antigravity" to "Antigravity", REPLAY_AGENT to "Replay",
)

/** One cell of a state grid: [content] with the pointer over it ([hovered]) and the ring ([focused]) forced. */
@Composable
private fun Cell(hovered: Boolean = false, focused: Boolean = false, content: @Composable () -> Unit) {
  CompositionLocalProvider(LocalShown provides Shown(hovered = hovered, focused = focused)) { content() }
}

/** A grid of states: a name column and five columns, as Kit.png's. */
@Composable
private fun StateGrid(heads: List<String>, rows: List<Pair<String, List<(@Composable () -> Unit)?>>>) {
  val c = Kit.colors
  val cell = ((GALLERY_W - 2 * GALLERY_PAD - 2 * KitSpace.s4 - GALLERY_NAME_W - 5 * KitSpace.s2) / 5).dp
  Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s3)) {
    Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) {
      Spacer(Modifier.width(GALLERY_NAME_W.dp))
      for (head in heads) BasicText(head, Modifier.width(cell), style = Kit.type.secondary.copy(color = c.inkMuted), maxLines = 1)
    }
    for ((name, cells) in rows) {
      Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically) {
        BasicText(name, Modifier.width(GALLERY_NAME_W.dp), style = Kit.type.secondary.copy(color = c.ink), maxLines = 2)
        for (content in cells) Box(Modifier.width(cell)) { if (content != null) content() else BasicText("—", style = Kit.type.secondary.copy(color = c.inkSubtle)) }
      }
    }
  }
}

private val STATES = listOf("Normal", "Hover", "Selected · pressed", "Focused", "Disabled")

/** Frame 2 of Kit.png: every part of the kit in the states the drawing has. */
@Composable
fun GalleryComponents() {
  val c = Kit.colors
  GalleryFrame("2 · Components", "Every part of the kit, drawn by the kit, in the states Kit.png draws. Hover and focus are forced for the picture.") {
    GalleryIsland("Buttons", "default · primary · ghost · run · icon · trigger") {
      fun button(kind: ButtonKind, label: String, run: Boolean = false): List<(@Composable () -> Unit)?> = listOf(
        { Cell { KitButton(label, {}, kind = kind, run = run) } }, { Cell(hovered = true) { KitButton(label, {}, kind = kind, run = run) } },
        { Cell(hovered = true) { KitButton(if (run) "Build" else label, {}, kind = kind, run = run) } }, { Cell(focused = true) { KitButton(label, {}, kind = kind, run = run) } },
        { Cell { KitButton(label, {}, kind = kind, run = run, enabled = false) } },
      )
      StateGrid(listOf("Normal", "Hover", "Pressed", "Focused", "Disabled"), listOf(
        "Default" to button(ButtonKind.Default, "Locate…"), "Primary" to button(ButtonKind.Primary, "Commit"), "Ghost" to button(ButtonKind.Ghost, "Generate"),
        "Run" to button(ButtonKind.Default, "Test", run = true),
        "Icon button 24" to listOf(
          { Cell { IconButton(GalleryIcons.plus, "Add", {}) } }, { Cell(hovered = true) { IconButton(GalleryIcons.plus, "Add", {}) } },
          { Cell { Box(Modifier.background(c.selection, RoundedCornerShape(KitRadius.dp.control))) { IconButton(GalleryIcons.layers, "Layers", {}, onSelection = true) } } },
          { Cell(focused = true) { IconButton(GalleryIcons.plus, "Add", {}) } }, { Cell { IconButton(GalleryIcons.plus, "Add", {}, enabled = false) } },
        ),
        "Menu trigger" to listOf(
          { Cell { MenuTrigger("This turn", false, {}) } }, { Cell(hovered = true) { MenuTrigger("This turn", false, {}) } }, { Cell { MenuTrigger("This turn", true, {}) } },
          { Cell(focused = true) { MenuTrigger("This turn", false, {}) } }, { Cell { MenuTrigger("This turn", false, {}, enabled = false) } },
        ),
      ))
      StateGrid(listOf("On · send", "Off · stop", "", "Focused", "Disabled"), listOf(
        "Round · send / stop" to listOf(
          { Cell { RoundButton(RoundKind.Send, "Send", {}) } }, { Cell { RoundButton(RoundKind.Stop, "Stop", {}) } }, null,
          { Cell(focused = true) { RoundButton(RoundKind.Stop, "Stop", {}) } }, { Cell { RoundButton(RoundKind.Send, "Send", {}, enabled = false) } },
        ),
        "Toggle" to listOf(
          { Cell { KitToggle(true, {}, "On") } }, { Cell { KitToggle(false, {}, "Off") } }, null,
          { Cell(focused = true) { KitToggle(true, {}, "On") } }, { Cell { KitToggle(true, {}, "On", enabled = false) } },
        ),
      ))
      StateGrid(listOf("Normal", "Hover", "Chosen", "Focused", "Disabled"), listOf(
        "Segmented" to listOf(
          { Cell { Segmented(listOf("Off", "Ask", "On"), 1, {}) } }, { Cell(hovered = true) { Segmented(listOf("Off", "Ask", "On"), 1, {}) } },
          { Cell { Segmented(listOf("Off", "Ask", "On"), 1, {}) } }, { Cell(focused = true) { Segmented(listOf("Off", "Ask", "On"), 1, {}) } },
          { Cell { Segmented(listOf("Off", "Ask", "On"), 1, {}, enabled = false) } },
        ),
      ))
    }
    GalleryIsland("Tabs", "editor tabs · island tabs") {
      EditorTabs(listOf(
        EditorTab("DECISIONS.md", EditorTabKind.Document(markdown = true)), EditorTab("working to 0.2.0", EditorTabKind.Thread(DotState.Working)),
        EditorTab("Commit 8c62a24", EditorTabKind.Diff), EditorTab("Improvements", EditorTabKind.Thread(DotState.Waiting)),
      ), open = 0, onOpen = {}, onClose = {})
      Cell(hovered = true) {
        EditorTabs(listOf(EditorTab("working to 0.2.0", EditorTabKind.Thread(DotState.Working))), open = -1, onOpen = {}, onClose = {})
      }
      IslandTabs(listOf(IslandTab("All"), IslandTab("Changed", 190), IslandTab("This thread"), IslandTab("Documents")), chosen = 1, onChoose = {})
      Cell(focused = true) { IslandTabs(listOf(IslandTab("All"), IslandTab("Changed", 190)), chosen = 1, onChoose = {}) }
    }
    GalleryIsland("Marks", "status dots · chips · agent badges") {
      Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s4), verticalAlignment = Alignment.CenterVertically) {
        for ((state, word, color) in listOf(Triple(DotState.Working, "Working", c.success), Triple(DotState.Waiting, "Waiting for you", c.warning), Triple(DotState.Failed, "Failed", c.danger), Triple(DotState.Idle, "Idle", c.inkMuted))) {
          Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1_5), verticalAlignment = Alignment.CenterVertically) {
            StatusDot(state)
            BasicText(word, style = Kit.type.secondary.copy(color = color))
          }
        }
      }
      Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) {
        Chip("brainstorming")
        Chip("#41 merged", icon = GalleryIcons.pr)
      }
      Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically) {
        for ((id, name) in GALLERY_AGENTS) AgentBadge(id, name)
        Spacer(Modifier.width(KitSpace.dp.s3))
        for ((id, name) in GALLERY_AGENTS) AgentBadge(id, name, size = BadgeSize.Inline)
      }
    }
    GalleryIsland("NOW and changes", "steps · change rows") {
      NowStep("Build #10 remove project", "1h 12m", live = true)
      NowStep("Codex check", "4m", live = false)
      Cell(hovered = true) { NowStep("Running grep -q \"exit\" /private/tmp/j3-dev-app/build.log", "12s", live = false, command = true) }
      Cell(focused = true) { NowStep("Research design system references", "9m", live = false) }
      NowCollapsedLine("207 earlier are in the thread")
      ChangeRow(ChangeKind.Added, "KitTokens.kt", "plugins/j3/src/j3/ui/kit", 212, 0)
      Cell(hovered = true) { ChangeRow(ChangeKind.Modified, "ThreadsPanel.kt", "plugins/j3/src/j3/ui", 48, 6) }
      ChangeRow(ChangeKind.Modified, "J3Colors.kt", "plugins/j3/src/j3/ui", 30, 81, selected = true)
      Cell(focused = true) { ChangeRow(ChangeKind.Deleted, "ThemeKeys.kt", "plugins/j3/src/j3/ui", 0, 44) }
    }
    GalleryIsland("Composer", "while a turn runs · idle") {
      for (running in listOf(true, false)) {
        ComposerWell(
          field = { BasicText(if (running) "Queue a message. ⌘↵ steers now" else "Ask Claude Code. ↵ sends", style = Kit.type.chat.copy(color = c.inkSubtle)) },
          bar = {
            j3.ui.chat.LineIcon(GalleryIcons.plus, c.inkMuted, size = Kit.size.icon.toFloat())
            Spacer(Modifier.weight(1f))
            BasicText("Auto", style = Kit.type.body.copy(color = c.ink))
            Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1_5), verticalAlignment = Alignment.CenterVertically) {
              AgentBadge("claude", "Claude Code", size = BadgeSize.Inline)
              BasicText("Opus 5.5 · Medium", style = Kit.type.body.copy(color = c.ink))
            }
            ComposerHint("Steer")
            RoundButton(if (running) RoundKind.Stop else RoundKind.Send, if (running) "Stop" else "Send", {})
          },
        )
      }
    }
    GalleryIsland("Details", "an island with facts, a meter and labels") {
      FactList(listOf(Fact("Workspace", "Default"), Fact("Branch", "j3/release-0.2.0", code = true), Fact("Folder", "~/XcodeProjects/j3/worktrees/release", code = true, path = true)))
      Meter(0.37f, "Context, 37 percent")
      SectionLabel("Working")
      SectionLabel("Needs you", tone = SectionTone.Warning, count = 4)
      SectionLabel("Documents", count = 43, expanded = true, onToggle = {})
      Cell(hovered = true) { SectionLabel("Documents", count = 43, expanded = false, onToggle = {}) }
      Cell(focused = true) { SectionLabel("Settled", count = 12, expanded = false, onToggle = {}) }
      ShowMore(12, {})
      Cell(hovered = true) { ShowMore(12, {}) }
    }
    GalleryIsland("Fields", "normal · hover · text · focused · disabled · error · warning") {
      Cell { KitField("", {}, placeholder = "Filter", icon = GalleryIcons.search) }
      Cell(hovered = true) { KitField("", {}, placeholder = "Filter", icon = GalleryIcons.search) }
      Cell { KitField("paper", {}, icon = GalleryIcons.search) }
      Cell(focused = true) { KitField("", {}, placeholder = "Filter", icon = GalleryIcons.search) }
      Cell { KitField("", {}, placeholder = "Filter", icon = GalleryIcons.search, enabled = false) }
      Cell { KitField("~/XcodeProjects/j4", {}, icon = GalleryIcons.folder, state = FieldState.Error("No such folder")) }
      Cell { KitField("~/Desktop/scratch", {}, icon = GalleryIcons.folder, state = FieldState.Warning("Not a git repository · threads stay in it")) }
    }
    GalleryIsland("Menu", "a submenu open · tooltip") {
      KitMenu(listOf(
        listOf(MenuItem("Open", GalleryIcons.file, "↵"), MenuItem("New", GalleryIcons.plus, submenu = listOf(listOf(MenuItem("File", GalleryIcons.file), MenuItem("Folder", GalleryIcons.folder))))),
        listOf(MenuItem("Copy path", GalleryIcons.copy, "⌥⌘C"), MenuItem("Rename…", GalleryIcons.rename, "⇧F6"), MenuItem("Move to Trash", GalleryIcons.trash, enabled = false)),
      ), onClose = {}, shownNav = MenuNav(focused = 1, sub = 1, subFocused = 0))
      Row(Modifier.kitPopupFrame().padding(horizontal = KitSpace.dp.s2, vertical = KitSpace.dp.s1), horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) {
        BasicText("Stop the turn", style = Kit.type.secondary.copy(color = c.ink))
        BasicText("⌘.", style = Kit.type.secondary.copy(color = c.inkMuted))
      }
    }
    GalleryIsland("Window", "tool strip · live pill · status bar · empty state") {
      Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s4), verticalAlignment = Alignment.Top) {
        ToolStrip(listOf(
          ToolButton(GalleryIcons.talk, "Threads", "⌘1", open = true) {}, ToolButton(GalleryIcons.folder, "Files", "⌘2", open = false) {},
          ToolButton(GalleryIcons.layers, "Artifacts", "⌘3", open = false) {}, ToolButton(GalleryIcons.pr, "Pull requests", "⌘4", open = false) {},
        ))
        Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) {
          LivePill("working to 0.2.0", "working · 14h 3m", {}, {})
          Cell(hovered = true) { LivePill("working to 0.2.0", "working · 14h 3m", {}, {}) }
        }
      }
      StatusBarLine(
        left = { StatusItem("j3 › working to 0.2.0 › turn 65"); StatusItem("Running until grep · 5m") },
        right = { StatusItem("1 working"); StatusItem("Context 37%"); Cell(hovered = true) { StatusItem("Claude week 17%") {} } },
      )
      Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        EmptyState(GalleryIcons.empty, "No pull requests yet", "A pull request of a thread's branch shows here when it is opened.", button = "Open on GitHub")
      }
    }
  }
}

/** The kit's rows, field, menu and tabs at the Appearance size [base] (dev pictures at 15 and 18: nothing may clip). */
@Composable
fun GalleryRows(base: Int) {
  val c = Kit.colors
  GalleryFrame("Rows at $base", "row1 ${Kit.size.row1} · row2 ${Kit.size.row2} · controlH ${Kit.size.controlH} · headerH ${Kit.size.headerH}") {
    GalleryIsland("Rows", "a list, a tree, a field, a menu, tabs") {
      KitRow(AnnotatedString("plan.md"), tail = AnnotatedString("docs"), fact = "2 min")
      KitRow(AnnotatedString("J3Colors.kt"), tail = AnnotatedString("plugins/j3/src/j3/ui"), fact = "Failed", factTone = RowFact.FAILED, selected = true)
      Cell(hovered = true) { KitRow(AnnotatedString("Ask before a command"), fact = "Waiting", factTone = RowFact.ASK) }
      NowStep("Build #10 remove project", "1h 12m", live = true)
      ChangeRow(ChangeKind.Modified, "ThreadsPanel.kt", "plugins/j3/src/j3/ui", 48, 6)
      KitField("", {}, placeholder = "Filter", icon = GalleryIcons.search)
      KitMenu(listOf(listOf(MenuItem("Open", GalleryIcons.file, "↵"), MenuItem("Rename…", GalleryIcons.rename, "⇧F6"))), onClose = {}, shownNav = MenuNav(focused = 0))
      EditorTabs(listOf(EditorTab("DECISIONS.md", EditorTabKind.Document(true)), EditorTab("working to 0.2.0", EditorTabKind.Thread(DotState.Working))), 0, {}, {})
      IslandTabs(listOf(IslandTab("All"), IslandTab("Changed", 190)), 1, {})
      KitButton("Commit", {}, kind = ButtonKind.Primary)
      Box(Modifier.height(1.dp).fillMaxWidth().background(c.border))
    }
  }
}

/** The whole gallery page for the theme that is on: frame 1 and frame 2, 720 wide, on the frame's ground. */
@Composable
fun KitGalleryPage(theme: String) {
  Column(
    Modifier.width(GALLERY_W.dp).background(Kit.colors.surfaceFrame).padding(GALLERY_PAD.dp),
    verticalArrangement = Arrangement.spacedBy(GALLERY_FRAME_GAP.dp),
  ) {
    Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically) {
      BasicText("Kit", style = Kit.type.title.copy(color = Kit.colors.ink))
      BasicText("j3 design system v2 · $theme · drawn by the kit · base ${Kit.px.body.size}", style = Kit.type.body.copy(color = Kit.colors.inkMuted))
    }
    GalleryTokens()
    GalleryComponents()
  }
}

/** The rows page at [base]. */
@Composable
fun KitGalleryRowsPage(base: Int) {
  Column(Modifier.width(GALLERY_W.dp).background(Kit.colors.surfaceFrame).padding(GALLERY_PAD.dp)) { GalleryRows(base) }
}

/** The gallery's tallest picture, and the Appearance sizes its rows are also drawn at. */
const val GALLERY_MAX_H = 12000
val GALLERY_ROW_BASES = listOf(15, 18)
