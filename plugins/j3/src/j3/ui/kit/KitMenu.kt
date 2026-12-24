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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import j3.ui.chat.LineIcon

/** A menu's own sizes: its least width. */
const val MENU_MIN_W = 260

/** One row of a [KitMenu]: [label], a 16 [icon] (the slot stays when there is none), a [shortcut], a [submenu] of groups. */
data class MenuItem(
  val label: String, val icon: List<String>? = null, val shortcut: String? = null, val enabled: Boolean = true,
  val submenu: List<List<MenuItem>>? = null, val run: () -> Unit = {},
)

/** The keys of a menu. */
enum class MenuKey { Up, Down, Home, End, Right, Left, Enter, Escape }

/** Where a menu's keys are: the focused row of the top level, and of the open submenu (null: none open). */
data class MenuNav(val focused: Int, val sub: Int? = null, val subFocused: Int = -1)

/** What a key does in a menu. */
sealed interface MenuResult {
  data class Move(val nav: MenuNav) : MenuResult
  /** Run the row at [index] of the top level, or of the open submenu ([inSub]). */
  data class Run(val index: Int, val inSub: Boolean) : MenuResult
  /** Close the menu; the focus goes back to what opened it. */
  data object CloseAndReturnFocus : MenuResult
  data object None : MenuResult
}

/** A row of a menu as its keys see it. */
data class MenuRowView(val enabled: Boolean, val sub: List<MenuRowView>? = null)

/** The next enabled row from [from] in [step] direction, round the ends (menus wrap, as the platform's do). */
private fun wrapMove(rows: List<MenuRowView>, from: Int, step: Int): Int {
  if (rows.none { it.enabled }) return from
  var index = from
  repeat(rows.size) {
    index = Math.floorMod(index + step, rows.size)
    if (rows[index].enabled) return index
  }
  return from
}

/**
 * A menu's keys, as the platform's menus: Up and Down wrap over the enabled rows; Home and End; Right opens a row's
 * submenu and focuses its first enabled row (nothing on a row without one); Left closes the submenu; Enter runs the
 * focused row; Escape closes the submenu, or the menu, and the focus goes back to its opener.
 */
fun menuKey(rows: List<MenuRowView>, nav: MenuNav, key: MenuKey): MenuResult {
  val sub = nav.sub?.let { rows.getOrNull(it)?.sub }
  if (sub != null) {
    return when (key) {
      MenuKey.Up -> MenuResult.Move(nav.copy(subFocused = wrapMove(sub, nav.subFocused, -1)))
      MenuKey.Down -> MenuResult.Move(nav.copy(subFocused = wrapMove(sub, nav.subFocused, +1)))
      MenuKey.Home -> MenuResult.Move(nav.copy(subFocused = wrapMove(sub, -1, +1)))
      MenuKey.End -> MenuResult.Move(nav.copy(subFocused = wrapMove(sub, sub.size, -1)))
      MenuKey.Left, MenuKey.Escape -> MenuResult.Move(nav.copy(sub = null, subFocused = -1))
      MenuKey.Right -> MenuResult.None
      MenuKey.Enter -> if (sub.getOrNull(nav.subFocused)?.enabled == true) MenuResult.Run(nav.subFocused, inSub = true) else MenuResult.None
    }
  }
  return when (key) {
    MenuKey.Up -> MenuResult.Move(nav.copy(focused = wrapMove(rows, if (nav.focused < 0) rows.size else nav.focused, -1)))
    MenuKey.Down -> MenuResult.Move(nav.copy(focused = wrapMove(rows, nav.focused, +1)))
    MenuKey.Home -> MenuResult.Move(nav.copy(focused = wrapMove(rows, -1, +1)))
    MenuKey.End -> MenuResult.Move(nav.copy(focused = wrapMove(rows, rows.size, -1)))
    MenuKey.Right -> {
      val row = rows.getOrNull(nav.focused)
      if (row?.enabled == true && row.sub != null) MenuResult.Move(nav.copy(sub = nav.focused, subFocused = wrapMove(row.sub, -1, +1))) else MenuResult.None
    }
    MenuKey.Left -> MenuResult.None
    MenuKey.Escape -> MenuResult.CloseAndReturnFocus
    MenuKey.Enter -> {
      val row = rows.getOrNull(nav.focused)
      when {
        row == null || !row.enabled -> MenuResult.None
        row.sub != null -> MenuResult.Move(nav.copy(sub = nav.focused, subFocused = wrapMove(row.sub, -1, +1)))
        else -> MenuResult.Run(nav.focused, inSub = false)
      }
    }
  }
}

/** The menu key of a key event, or null. */
fun menuKeyOf(key: Key): MenuKey? = when (key) {
  Key.DirectionUp -> MenuKey.Up
  Key.DirectionDown -> MenuKey.Down
  Key.MoveHome -> MenuKey.Home
  Key.MoveEnd -> MenuKey.End
  Key.DirectionRight -> MenuKey.Right
  Key.DirectionLeft -> MenuKey.Left
  Key.Enter, Key.NumPadEnter -> MenuKey.Enter
  Key.Escape -> MenuKey.Escape
  else -> null
}

/** The height of a separator with its margins: 1 px and `s1` over and under it. */
const val MENU_SEPARATOR_H = 1 + 2 * KitSpace.s1

/** How far down the row at [index] stands in a menu of [groups] with rows [row] high: its rows and separators before it. */
fun submenuTop(groups: List<List<MenuItem>>, index: Int, row: Int): Int {
  var seen = 0
  var top = 0
  for ((groupIndex, group) in groups.withIndex()) {
    if (groupIndex > 0) top += MENU_SEPARATOR_H
    for (item in group) {
      if (seen == index) return top
      top += row
      seen++
    }
  }
  return top
}

/** A menu row's colours: its ground, its words, its icon, its shortcut. */
data class MenuRowLook(val ground: Color, val label: Color, val icon: Color, val shortcut: Color)

/**
 * A menu row's look: under the pointer or the keys, `selection` with `ink` words and icon and the shortcut in
 * `inkOnSelectionMuted`; else `ink` words, `inkMuted` icon and shortcut; disabled `inkSubtle`.
 */
fun menuRowLook(selected: Boolean, enabled: Boolean, colors: KitColors): MenuRowLook = when {
  !enabled -> MenuRowLook(Color.Transparent, colors.inkSubtle, colors.inkSubtle, colors.inkSubtle)
  selected -> MenuRowLook(colors.selection, colors.ink, colors.ink, colors.inkOnSelectionMuted)
  else -> MenuRowLook(Color.Transparent, colors.ink, colors.inkMuted, colors.inkMuted)
}

private fun views(groups: List<List<MenuItem>>): List<MenuRowView> = groups.flatten().map { item -> MenuRowView(item.enabled, item.submenu?.let(::views)) }

/**
 * A menu (the user's ContextMenu): the popup frame, padding `s1`, at least 260 wide; rows of `row1`, padding 0 × `s2`,
 * gap `s2`, corner `radius-control`; a 16 icon slot in every row; the shortcut at the right; a 12 chevron for a
 * submenu, which opens beside its row; separators of 1 px `border` between [groups], with a margin of `s1` × `s2`. It
 * takes the focus when it opens (a picture passes [shownNav] and keeps it); [onClose] is called after a row runs or on Escape, and the caller gives the focus
 * back to the opener. Typing jumps to a row. [head] stands over the rows and is none.
 */
@Composable
fun KitMenu(groups: List<List<MenuItem>>, onClose: () -> Unit, modifier: Modifier = Modifier, shownNav: MenuNav? = null, head: String? = null) {
  val items = groups.flatten()
  val rows = views(groups)
  // A picture starts the menu where [shownNav] says: a row under the keys, a submenu open.
  var nav by remember { mutableStateOf(shownNav ?: MenuNav(focused = -1)) }
  var word by remember { mutableStateOf("") }
  var wordAt by remember { mutableStateOf(0L) }
  val requester = remember { FocusRequester() }
  LaunchedEffect(Unit) { if (shownNav == null) requester.requestFocus() }
  fun run(index: Int, inSub: Boolean) {
    val item = if (inSub) nav.sub?.let { items[it].submenu?.flatten()?.getOrNull(index) } else items.getOrNull(index)
    if (item != null && item.enabled) {
      onClose()
      item.run()
    }
  }
  Row(verticalAlignment = Alignment.Top) {
    MenuColumn(
      groups, focused = nav.focused,
      modifier.focusRequester(requester).focusable().onKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
        val key = menuKeyOf(event.key)
        if (key == null) {
          val letter = event.utf16CodePoint.toChar()
          if (!letter.isLetterOrDigit()) return@onKeyEvent false
          val now = System.currentTimeMillis()
          word = typedWord(word, letter, wordAt, now)
          wordAt = now
          // Typing jumps in the level that has the keys: the open submenu, else the menu.
          val sub = nav.sub?.let { items[it].submenu?.flatten() }
          if (sub != null) typeJump(sub.map { it.label }, word, maxOf(nav.subFocused, 0)) { sub[it].enabled }?.let { nav = nav.copy(subFocused = it) }
          else typeJump(items.map { it.label }, word, maxOf(nav.focused, 0)) { items[it].enabled }?.let { nav = nav.copy(focused = it) }
          return@onKeyEvent true
        }
        when (val result = menuKey(rows, nav, key)) {
          is MenuResult.Move -> nav = result.nav
          is MenuResult.Run -> run(result.index, result.inSub)
          MenuResult.CloseAndReturnFocus -> onClose()
          MenuResult.None -> {}
        }
        true
      },
      onHover = { nav = nav.copy(focused = it, sub = if (items[it].submenu != null) it else null, subFocused = -1) },
      onRun = { index -> if (items[index].submenu != null) nav = nav.copy(focused = index, sub = index) else run(index, inSub = false) }, head = head,
    )
    val open = nav.sub?.let { items.getOrNull(it)?.submenu }
    if (open != null) {
      // Beside its row: as far down as the row stands in the menu, the separators before it counted.
      MenuColumn(open, focused = nav.subFocused, Modifier.padding(top = submenuTop(groups, nav.sub!!, Kit.size.row1).dp), onHover = { nav = nav.copy(subFocused = it) }, onRun = { run(it, inSub = true) })
    }
  }
}

/** One level of a menu: its frame, groups and rows. */
@Composable
private fun MenuColumn(groups: List<List<MenuItem>>, focused: Int, modifier: Modifier, head: String? = null, onHover: (Int) -> Unit, onRun: (Int) -> Unit) {
  val colors = Kit.colors
  // As wide as its widest row, 260 at least: each level is measured on its own.
  Column(modifier.width(androidx.compose.foundation.layout.IntrinsicSize.Max).widthIn(min = MENU_MIN_W.dp).kitPopupFrame().padding(KitSpace.dp.s1)) {
    var index = 0
    if (head != null) BasicText(head, Modifier.padding(horizontal = KitSpace.dp.s2, vertical = KitSpace.dp.s0_5), style = Kit.type.bodyStrong.copy(color = colors.ink))
    groups.forEachIndexed { groupIndex, group ->
      if (groupIndex > 0) {
        Box(Modifier.fillMaxWidth().padding(vertical = KitSpace.dp.s1, horizontal = KitSpace.dp.s2).height(1.dp).background(colors.border))
      }
      for (item in group) {
        val at = index++
        MenuRow(item, selected = at == focused, onHover = { onHover(at) }, onRun = { onRun(at) })
      }
    }
  }
}

@Composable
private fun MenuRow(item: MenuItem, selected: Boolean, onHover: () -> Unit, onRun: () -> Unit) {
  val colors = Kit.colors
  val look = menuRowLook(selected, item.enabled, colors)
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  LaunchedEffect(hovered) { if (hovered && item.enabled) onHover() }
  // Long project and agent menus scroll. Keep the keyboard choice visible without moving a row under the pointer.
  val sight = remember { BringIntoViewRequester() }
  LaunchedEffect(selected) { if (selected && !hovered) sight.bringIntoView() }
  Row(
    Modifier.fillMaxWidth().height(Kit.size.row1.dp).bringIntoViewRequester(sight).clip(shape).background(look.ground, shape).hoverable(source)
      .focusProperties { canFocus = false }
      .clickable(interactionSource = source, indication = null, enabled = item.enabled, onClick = onRun)
      .semantics(mergeDescendants = true) {
        contentDescription = listOfNotNull(item.label, item.shortcut).joinToString(", ")
        role = Role.Button
        this.selected = selected
        if (!item.enabled) disabled()
      }
      .padding(horizontal = KitSpace.dp.s2),
    horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.size(Kit.size.icon.dp)) { if (item.icon != null) LineIcon(item.icon, look.icon, size = Kit.size.icon.toFloat()) }
    BasicText(item.label, Modifier.weight(1f), style = Kit.type.body.copy(color = look.label), maxLines = 1)
    if (item.shortcut != null) BasicText(item.shortcut, style = Kit.type.body.copy(color = look.shortcut), maxLines = 1)
    if (item.submenu != null) FoldChevron(false, look.icon, Modifier.size(TRIGGER_CHEVRON.dp)) else Spacer(Modifier.width(0.dp))
  }
}
