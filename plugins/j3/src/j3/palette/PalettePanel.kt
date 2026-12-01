package j3.palette

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import j3.ui.J3Palette
import j3.ui.Shade
import j3.ui.shadeColor
import j3.ui.statusColor
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.Text

/** A picture a row starts with that the palette does not draw itself: the type mark of a file, the icon of an action. [width] and [height] are its size as it is drawn. */
internal class RowIcon(val image: ImageBitmap, val width: Float, val height: Float)

/** The outline of the palette, and the line above its last line: colours the board gives and the theme does not have. */
internal val PALETTE_LINE = Shade(0xC9CCD6, 0x4E5157)
private val LAST_LINE = Shade(0xEBECF0, 0x2B2D30)

private val TEXT = 13.sp
private val TEXT_LINE = 19.5.sp
private val SMALL = 12.sp
private val SMALL_LINE = 18.sp

/** What stands under the field, top to bottom: the head of a section, a row, or a single line. */
private sealed interface Entry {
  data class Head(val title: String, val first: Boolean) : Entry
  data class RowOf(val item: PaletteItem) : Entry
  data class Line(val text: String) : Entry
}

private fun entriesOf(results: PaletteResults, line: String?): List<Entry> {
  val out = ArrayList<Entry>()
  fun section(title: String, rows: List<PaletteItem>) {
    if (rows.isEmpty()) return
    out += Entry.Head(title, out.isEmpty())
    rows.mapTo(out) { Entry.RowOf(it) }
  }
  section("Threads", results.threads)
  section("Symbols", results.symbols)
  section("Files", results.files)
  section("Text", results.text)
  if (results.stoppedEarly) out += Entry.Line(STOPPED_EARLY)
  section("Actions", results.actions)
  if (line != null) out += Entry.Line(line)
  return out
}

/**
 * The palette as the board `Palette` draws it, top to bottom: the scope tabs with the box `All projects` at their
 * right; the field; the sections, each head only when it has rows, or the one line that says why there are none;
 * and the last line with what the keys do. The keys are the field's: Tab and Shift+Tab go through the scopes, Up
 * and Down through the rows, Enter, ⌘Enter and ⌥Enter go to [press] with the selected row, and do nothing while the
 * rows on show were found for something else than the palette says now. A click on a row is its Enter.
 */
@Composable
internal fun PalettePanel(model: PaletteModel, where: PaletteWhere, icon: (PaletteItem) -> RowIcon?, press: (PaletteKey, PaletteItem, PaletteAsk) -> Unit, close: () -> Unit) {
  val shown by model.shown.collectAsState()
  val ask by model.ask.collectAsState()
  val said by model.said.collectAsState()
  val field = rememberTextFieldState(model.ask.value.query)
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { focus.requestFocus() }
  LaunchedEffect(Unit) { snapshotFlow { field.text.toString() }.collect { model.type(it) } }
  val colors = JewelTheme.globalColors
  val dim = shadeColor(J3Palette.dim)
  val soft = shadeColor(J3Palette.soft)
  val entries = shown.asked?.let { asked -> entriesOf(shown.results, emptyLine(asked, where, shown.results)) }.orEmpty()
  val current = shown.current
  Column(Modifier.fillMaxSize().background(shadeColor(J3Palette.panel))) {
    Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 8.dp).height(26.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
      for (scope in PaletteScope.entries) ScopeTab(scope.title, scope == ask.scope) { model.scope(scope); focus.requestFocus() }
      Spacer(Modifier.weight(1f))
      // With nothing in front every project is searched: the box says so, and cannot claim a narrowing that is not there.
      CheckboxRow(
        "All projects", checked = ask.allProjects || where.threadId == null, onCheckedChange = { model.allProjects(it); focus.requestFocus() }, enabled = where.threadId != null,
        textStyle = JewelTheme.defaultTextStyle.copy(color = soft, fontSize = SMALL),
      )
    }
    val shape = RoundedCornerShape(8.dp)
    Row(
      Modifier.padding(horizontal = 10.dp, vertical = 8.dp).fillMaxWidth().background(shadeColor(J3Palette.window), shape).border(1.dp, colors.outlines.focused, shape)
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { focus.requestFocus() }.padding(horizontal = 12.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
      Canvas(Modifier.size(16.dp)) {
        val w = size.width
        drawCircle(dim, radius = w * 7f / 24f, center = Offset(w * 11f / 24f, w * 11f / 24f), style = Stroke(width = w * 1.8f / 24f))
        drawLine(dim, Offset(w * 16.5f / 24f, w * 16.5f / 24f), Offset(w * 20f / 24f, w * 20f / 24f), strokeWidth = w * 1.8f / 24f, cap = StrokeCap.Round)
      }
      Box(Modifier.weight(1f).height(22.dp), contentAlignment = Alignment.CenterStart) {
        if (field.text.isEmpty()) Text("Search", color = dim, fontSize = 15.sp, maxLines = 1)
        BasicTextField(
          state = field, lineLimits = TextFieldLineLimits.SingleLine,
          textStyle = JewelTheme.defaultTextStyle.copy(color = colors.text.normal, fontSize = 15.sp), cursorBrush = SolidColor(colors.text.normal),
          modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Search" }.onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent event.key == Key.Tab
            when (event.key) {
              Key.DirectionDown -> { model.move(true); true }
              Key.DirectionUp -> { model.move(false); true }
              // The scope is another one, and the caret stays in the field.
              Key.Tab -> { model.scope(nextScope(model.ask.value.scope, forward = !event.isShiftPressed)); true }
              Key.Enter, Key.NumPadEnter -> {
                val key = if (event.isMetaPressed) PaletteKey.BESIDE else if (event.isAltPressed) PaletteKey.ADD else PaletteKey.OPEN
                // Nothing while the rows belong to an older ask: the row under the selection is not what was asked for.
                model.ask.value.copy(query = field.text.toString()).let { now -> model.toRun(now)?.let { press(key, it, now) } }
                true
              }
              Key.Escape -> { close(); true }
              else -> false
            }
          },
        )
      }
    }
    val list = rememberLazyListState()
    val density = LocalDensity.current
    // The selected row is kept in view: the list moves only when the row is not all there.
    // Looked at again for other rows too: rows that took the place of as many others may have left the selected one out of sight.
    LaunchedEffect(shown.selected, entries.size, shown.asked, current?.key) {
      val at = entries.indexOfFirst { it is Entry.RowOf && it.item.key == current?.key }
      if (at < 0) return@LaunchedEffect
      val seen = list.layoutInfo.visibleItemsInfo
      val row = seen.firstOrNull { it.index == at }
      val height = list.layoutInfo.viewportEndOffset - list.layoutInfo.viewportStartOffset
      when {
        // The head of its section comes with the first row of it.
        row == null && (seen.isEmpty() || at < seen.first().index) || row != null && row.offset < 0 -> list.scrollToItem((if (entries.getOrNull(at - 1) is Entry.Head) at - 1 else at).coerceAtLeast(0))
        row == null -> list.scrollToItem(at, -(height - with(density) { 32.dp.roundToPx() }).coerceAtLeast(0))
        row.offset + row.size > height -> list.scrollToItem(at, -(height - row.size).coerceAtLeast(0))
      }
    }
    LazyColumn(Modifier.fillMaxWidth().weight(1f).padding(start = 6.dp, end = 6.dp, bottom = 6.dp), state = list) {
      items(entries.size, key = { index -> when (val entry = entries[index]) { is Entry.Head -> "head:" + entry.title; is Entry.RowOf -> entry.item.key; is Entry.Line -> "line:" + entry.text } }) { index ->
        when (val entry = entries[index]) {
          // As high as the board's: its padding above, its letters, 2 px under them.
          is Entry.Head -> Box(Modifier.fillMaxWidth().height(if (entry.first) 25.dp else 27.dp).padding(start = 10.dp, end = 10.dp, bottom = 2.dp), contentAlignment = Alignment.BottomStart) {
            Text(entry.title.uppercase(), color = dim, fontSize = 11.sp, lineHeight = 16.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.04.em, maxLines = 1)
          }
          is Entry.RowOf -> ItemRow(entry.item, entry.item.key == current?.key, shown.asked?.query.orEmpty(), icon) { shown.asked?.let { asked -> press(PaletteKey.OPEN, entry.item, asked) } }
          is Entry.Line -> Box(Modifier.fillMaxWidth().height(32.dp).padding(horizontal = 10.dp), contentAlignment = Alignment.CenterStart) {
            Text(entry.text, color = dim, fontSize = TEXT, lineHeight = TEXT_LINE, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
      }
    }
    val line = shadeColor(LAST_LINE)
    Row(
      Modifier.fillMaxWidth().height(33.dp).drawBehind { drawLine(line, Offset(0f, 0f), Offset(size.width, 0f), strokeWidth = 1.dp.toPx()) }.padding(horizontal = 14.dp),
      horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
      val line = said
      // A row that did not open says so here, until something else is asked.
      if (line != null) Text(line, color = dim, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      else {
        for (word in listOf("↑↓ move", "⏎ open", "⌘⏎ open beside", "⌥⏎ add to message")) Text(word, color = dim, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1)
        Spacer(Modifier.weight(1f))
        Text("Tab: next scope", color = dim, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1)
      }
    }
  }
}

@Composable
private fun ScopeTab(title: String, picked: Boolean, pick: () -> Unit) {
  Text(
    title, color = if (picked) Color.White else shadeColor(J3Palette.soft), fontSize = TEXT, lineHeight = TEXT_LINE, maxLines = 1,
    modifier = Modifier.background(if (picked) shadeColor(TAB_PICKED) else Color.Transparent, RoundedCornerShape(6.dp))
      .semantics { role = Role.Tab; selected = picked }.clickable(onClick = pick).padding(horizontal = 12.dp, vertical = 3.dp),
  )
}

/** The ground of the picked scope tab, under white letters in both themes. */
private val TAB_PICKED = Shade(0x3574F0, 0x2E436E)

/** [text] with the places [marks] in amber and semibold, as the board marks a match. */
@Composable
private fun marked(text: String, marks: List<IntRange>): AnnotatedString {
  val amber = shadeColor(J3Palette.amber)
  return buildAnnotatedString {
    append(text)
    for (mark in marks) if (mark.first >= 0 && mark.last < text.length && mark.first <= mark.last) addStyle(SpanStyle(color = amber, fontWeight = FontWeight.SemiBold), mark.first, mark.last + 1)
  }
}

@Composable
private fun ItemRow(item: PaletteItem, picked: Boolean, query: String, icon: (PaletteItem) -> RowIcon?, open: () -> Unit) {
  val colors = JewelTheme.globalColors
  val dim = shadeColor(J3Palette.dim)
  val side = if (picked) shadeColor(J3Palette.onSelection) else dim
  val drawn = remember(item.key) { icon(item) }
  Row(
    Modifier.fillMaxWidth().background(if (picked) shadeColor(J3Palette.selection) else Color.Transparent, RoundedCornerShape(6.dp))
      .semantics { selected = picked }.clickable(onClick = open).height(32.dp).padding(horizontal = 10.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    when (item) {
      is PaletteItem.ThreadItem -> Bubble(statusColor(item.status))
      is PaletteItem.MessageItem -> Bubble(dim)
      is PaletteItem.SettingItem -> Gear(shadeColor(J3Palette.soft))
      is PaletteItem.FileItem -> if (drawn != null) Image(drawn.image, null, Modifier.size(drawn.width.dp, drawn.height.dp))
      // The names of the actions stand in one line, with an icon or without.
      is PaletteItem.CommandItem -> Box(Modifier.size(15.dp), contentAlignment = Alignment.Center) { if (drawn != null) Image(drawn.image, null, Modifier.size(15.dp)) }
      is PaletteItem.TextItem -> {}
      is PaletteItem.SymbolItem -> Text(item.kind, color = dim, fontSize = 11.sp, maxLines = 1, modifier = Modifier.width(34.dp))
    }
    val main: AnnotatedString = when (item) {
      is PaletteItem.ThreadItem -> marked(item.title, highlight(item.title, query))
      is PaletteItem.MessageItem -> {
        // The title, and dim after it the words of the message between curly quotes, the match marked in them.
        val words = marked(item.snippet, highlight(item.snippet, query))
        buildAnnotatedString {
          append(item.threadTitle)
          pushStyle(SpanStyle(color = side))
          append(" · “")
          append(words)
          append("”")
          pop()
        }
      }
      is PaletteItem.FileItem -> item.path.substringAfterLast('/').let { name -> marked(name, highlight(name, query)) }
      is PaletteItem.TextItem -> marked(item.text, listOf(item.at))
      is PaletteItem.CommandItem -> marked(item.name, highlight(item.name, query))
      is PaletteItem.SymbolItem -> marked(item.name, highlight(item.name, query))
      is PaletteItem.SettingItem -> marked(item.name, highlight(item.name, query))
    }
    if (item is PaletteItem.SymbolItem) {
      // As the board `Structure` draws a symbol: the name and its place in the letters of code, the repository between them.
      val mono = JewelTheme.editorTextStyle.fontFamily
      Text(main, color = colors.text.normal, fontSize = SMALL, fontFamily = mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(item.repository, color = side, fontSize = TEXT, lineHeight = TEXT_LINE, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      Text(item.place, color = side, fontSize = SMALL, fontFamily = mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    else Text(main, color = colors.text.normal, fontSize = TEXT, lineHeight = TEXT_LINE, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    val detail = when (item) {
      is PaletteItem.ThreadItem -> item.detail
      is PaletteItem.MessageItem -> item.detail
      is PaletteItem.FileItem -> item.path.substringBeforeLast('/', "")
      is PaletteItem.TextItem -> "${item.path}:${item.line}"
      is PaletteItem.SettingItem -> item.value
      is PaletteItem.CommandItem, is PaletteItem.SymbolItem -> ""
    }
    if (detail.isNotEmpty()) Text(detail, color = side, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 2.dp))
    // The key of an action, in its outlined chip.
    if (item is PaletteItem.CommandItem && item.shortcut.isNotEmpty()) {
      Text(
        item.shortcut, color = shadeColor(J3Palette.soft), fontSize = 11.sp, lineHeight = 16.5.sp, maxLines = 1,
        modifier = Modifier.border(1.dp, shadeColor(J3Palette.line), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp),
      )
    }
  }
}

/** The bubble a thread row starts with, in [ink]: the board's own outline. */
@Composable
private fun Bubble(ink: Color) {
  Canvas(Modifier.size(15.dp)) {
    val u = size.width / 24f
    val path = Path().apply {
      moveTo(21 * u, 15 * u)
      quadraticTo(21 * u, 17 * u, 19 * u, 17 * u)
      lineTo(8 * u, 17 * u)
      lineTo(3 * u, 21 * u)
      lineTo(3 * u, 5 * u)
      quadraticTo(3 * u, 3 * u, 5 * u, 3 * u)
      lineTo(19 * u, 3 * u)
      quadraticTo(21 * u, 3 * u, 21 * u, 5 * u)
      close()
    }
    drawPath(path, ink, style = Stroke(width = 2 * u, join = StrokeJoin.Round))
  }
}

/** What a settings row starts with: the board's ring with its four marks. */
@Composable
private fun Gear(ink: Color) {
  Canvas(Modifier.size(15.dp)) {
    val u = size.width / 24f
    val stroke = 1.8f * u
    drawCircle(ink, radius = 3 * u, center = Offset(12 * u, 12 * u), style = Stroke(width = stroke))
    for ((from, to) in listOf(Offset(12f, 2f) to Offset(12f, 5f), Offset(12f, 19f) to Offset(12f, 22f), Offset(2f, 12f) to Offset(5f, 12f), Offset(19f, 12f) to Offset(22f, 12f))) {
      drawLine(ink, Offset(from.x * u, from.y * u), Offset(to.x * u, to.y * u), strokeWidth = stroke, cap = StrokeCap.Round)
    }
  }
}
