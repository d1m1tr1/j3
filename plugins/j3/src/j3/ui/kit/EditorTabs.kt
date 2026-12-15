package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selectableGroup
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import j3.ui.tabsThatFit

/** The underline of an open tab, and of the chosen island tab. */
const val TAB_UNDERLINE = 2

/** What an editor tab holds: a document (with `M↓` for markdown), a thread (with its dot), a diff. */
sealed interface EditorTabKind {
  data class Document(val markdown: Boolean) : EditorTabKind
  data class Thread(val state: DotState) : EditorTabKind
  data object Diff : EditorTabKind
}

/** One editor tab. */
data class EditorTab(val title: String, val kind: EditorTabKind)

/** A tab's colours: its words, its underline (null: none). */
data class TabLook(val ink: Color, val underline: Color?)

/** An editor or island tab's look: open (chosen), `ink` over a 2 px `accentText` underline; the others `inkMuted`. */
fun kitTabLook(open: Boolean, colors: KitColors): TabLook = if (open) TabLook(colors.ink, colors.accentText) else TabLook(colors.inkMuted, null)

/** What an editor tab says: its title, and a thread's state ("working to 0.2.0, Working"). */
fun editorTabSaid(tab: EditorTab): String = when (val kind = tab.kind) {
  is EditorTabKind.Thread -> "${tab.title}, ${kind.state.name}"
  else -> tab.title
}

/** The mark of a markdown document. */
const val MARKDOWN_MARK = "M↓"

/**
 * The tabs that stand in a strip [room] wide, by index, with the [open] one always among them: the rest go to the
 * chevron's menu ([tabsThatFit]); never a second row.
 */
fun editorTabsShown(widths: List<Int>, gap: Int, room: Int, more: Int, open: Int): List<Int> = tabsThatFit(widths, gap, room, more, open)

/**
 * Editor tabs: a strip `headerH` high, gap `s1`, padding 0 × `s2`; each tab padding 0 × `s3`, gap `s1_5`; the open one
 * `ink` over its underline, the others `inkMuted`; a `×` in `secondary` `inkMuted` on the open and the hovered tab.
 * Tabs that do not fit go to a chevron [MenuTrigger] with a [KitMenu]. Left and Right while the strip has focus move
 * the open tab ([segmentedMove]); the platform keeps ⌘W, ⌘⇧] and ⌘⇧[.
 */
@Composable
fun EditorTabs(tabs: List<EditorTab>, open: Int, onOpen: (Int) -> Unit, onClose: (Int) -> Unit, modifier: Modifier = Modifier) {
  var menuOpen by remember { mutableStateOf(false) }
  var focused by remember { mutableStateOf(false) }
  val strip = remember { androidx.compose.ui.focus.FocusRequester() }
  val current by androidx.compose.runtime.rememberUpdatedState(open)
  val gap = KitSpace.s1
  Row(
    // The strip is one Tab stop: its ring shows while it has the focus.
    modifier.height(Kit.size.headerH.dp).kitFocusRing(j3.ui.LocalShown.current?.focused ?: focused, androidx.compose.foundation.shape.RoundedCornerShape(KitRadius.dp.control))
      .padding(horizontal = KitSpace.dp.s2)
      .focusRequester(strip).onFocusChanged { focused = it.isFocused }
      .onKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
        val next = segmentedMove(current, tabs.map { true }, event.key) ?: return@onKeyEvent false
        if (next >= 0 && next != current) onOpen(next)
        true
      }
      .focusable().semantics { selectableGroup() },
    verticalAlignment = Alignment.CenterVertically,
  ) {
    var hidden by remember { mutableStateOf(emptyList<Int>()) }
    Layout(
      content = {
        // A click on a tab also gives the strip the focus, so the arrows go on from there.
        tabs.forEachIndexed { index, tab -> EditorTabCell(tab, index == open, { onOpen(index); strip.requestFocus() }, { onClose(index) }) }
        Box { MenuTrigger("", menuOpen, { menuOpen = !menuOpen }, said = "More tabs") }
      },
      modifier = Modifier.weight(1f).fillMaxHeight(),
    ) { measurables, constraints ->
      val loose = Constraints(maxHeight = constraints.maxHeight)
      val placed = measurables.map { it.measure(loose) }
      val more = placed.last()
      val cells = placed.dropLast(1)
      val gapPx = gap.dp.roundToPx()
      val room = if (constraints.hasBoundedWidth) constraints.maxWidth else Int.MAX_VALUE
      val shown = editorTabsShown(cells.map { it.width }, gapPx, room, more.width + gapPx, open)
      val off = tabs.indices - shown.toSet()
      if (off != hidden) hidden = off
      layout(if (constraints.hasBoundedWidth) constraints.maxWidth else cells.sumOf { it.width }, constraints.maxHeight) {
        var x = 0
        for (index in shown) {
          cells[index].place(x, (constraints.maxHeight - cells[index].height) / 2)
          x += cells[index].width + gapPx
        }
        if (off.isNotEmpty()) more.place(x, (constraints.maxHeight - more.height) / 2)
      }
    }
    // The tabs that are off the strip now: a tab that went since the last layout is left out.
    val off = hidden.filter { it in tabs.indices }
    if (menuOpen && off.isNotEmpty()) {
      // A popup that takes the keys; when it closes the focus goes back to the strip.
      val close: () -> Unit = {
        menuOpen = false
        strip.requestFocus()
      }
      androidx.compose.ui.window.Popup(onDismissRequest = close, properties = androidx.compose.ui.window.PopupProperties(focusable = true)) {
        KitMenu(listOf(off.map { index -> MenuItem(tabs[index].title, run = { onOpen(index) }) }), onClose = close)
      }
    }
  }
}

@Composable
private fun EditorTabCell(tab: EditorTab, open: Boolean, onOpen: () -> Unit, onClose: () -> Unit) {
  val colors = Kit.colors
  val look = kitTabLook(open, colors)
  val source = remember { MutableInteractionSource() }
  val isHovered by source.collectIsHoveredAsState()
  val hovered = j3.ui.LocalShown.current?.hovered ?: isHovered
  // As wide as the words: the underline fills the tab's own width.
  Column(
    Modifier.fillMaxHeight().width(androidx.compose.foundation.layout.IntrinsicSize.Max).hoverable(source).focusProperties { canFocus = false }
      .clickable(interactionSource = source, indication = null, role = Role.Tab, onClick = onOpen)
      .semantics {
        selected = open
        role = Role.Tab
        // A thread's state is said with its name: the dot alone says nothing.
        contentDescription = editorTabSaid(tab)
      },
  ) {
    Row(
      Modifier.weight(1f).padding(horizontal = KitSpace.dp.s3),
      horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1_5), verticalAlignment = Alignment.CenterVertically,
    ) {
      when (val kind = tab.kind) {
        is EditorTabKind.Document -> if (kind.markdown) BasicText(MARKDOWN_MARK, style = Kit.type.badge.copy(color = colors.accentText, fontFamily = Kit.type.code.fontFamily))
        is EditorTabKind.Thread -> StatusDot(kind.state)
        EditorTabKind.Diff -> {}
      }
      BasicText(tab.title, style = Kit.type.body.copy(color = look.ink), maxLines = 1)
      if (open || hovered) {
        BasicText(
          "×", Modifier.clickable(onClick = onClose).focusProperties { canFocus = false }.semantics { contentDescription = "Close ${tab.title}" },
          style = Kit.type.secondary.copy(color = colors.inkMuted),
        )
      }
    }
    Box(Modifier.fillMaxWidth().height(TAB_UNDERLINE.dp).background(look.underline ?: Color.Transparent))
  }
}
