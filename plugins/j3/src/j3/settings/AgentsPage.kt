package j3.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.update
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import j3.agents.AgentDefinitions
import j3.ui.J3Palette
import j3.ui.shadeColor
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import javax.swing.JComponent
import javax.swing.JTextArea
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/** The colour of the words under a row's name (board `Agents`): green, amber, dim or red. */
@Composable
private fun toneColor(tone: j3.agents.RowTone): Color = when (tone) {
  j3.agents.RowTone.GOOD -> shadeColor(J3Palette.green)
  j3.agents.RowTone.ATTENTION -> shadeColor(J3Palette.amber)
  j3.agents.RowTone.DIM -> shadeColor(J3Palette.dim)
  j3.agents.RowTone.BAD -> shadeColor(J3Palette.red)
}

/** Replay's row and an agent the user added, in the words of the Agents board: [row] as the older page made it. */
internal fun pageRowOf(row: AgentRowView, hidden: Set<String>): AgentsPageRow {
  val ready = row.status == AgentDot.READY
  val words = if (row.line == PART_OF_J3) "Ready · part of j3" else row.line
  val tone = when {
    row.line == PART_OF_J3 -> j3.agents.RowTone.GOOD
    row.status == AgentDot.ATTENTION -> j3.agents.RowTone.ATTENTION
    ready -> j3.agents.RowTone.DIM
    else -> j3.agents.RowTone.BAD
  }
  return AgentsPageRow(row.id, row.name, row.mark, words, tone, row.buttons.map { RowAction(it, it.label, it == AgentButton.INSTALL) }, PickerSwitch(ready && row.id !in hidden, ready), row.mono)
}

const val CHECK_AGAIN: String = "Check again"
const val LOOK_SETTING: String = "Look for new versions of agents"

/** The switch under it (issue #18): Check for Updates asks for j3's own newest release. */
const val J3_VERSIONS_SETTING: String = "Look for new versions of j3"

/** The dim line under `Look for new versions of j3`: the one place asked, and when. */
fun j3VersionsNote(host: String): String =
  "When you choose Check for Updates, j3 asks $host for the newest release of j3. It sends no account and no id. It never asks by itself."

/** A heading above a group of rows, as the settings pages and the welcome page write them. */
@Composable
internal fun SectionHeading(text: String) {
  Text(text, color = JewelTheme.globalColors.text.info, fontSize = 12.sp)
}

/** The line of the frame round the agents and between two of them (board `Settings`: `#2B2D30`). */
private val FRAME_LINE = J3Palette.hover

/**
 * A button of a row as the board draws it: a thin outline, corners of 6, 3 by 10 around its words; the [primary]
 * one filled in the accent colour with white words. One that cannot be pressed is drawn at 45 %. A [tip] is said
 * under the pointer, also over a button that cannot be pressed.
 */
@Composable
private fun RowButton(words: String, enabled: Boolean = true, primary: Boolean = false, tip: String? = null, press: () -> Unit) {
  val shape = RoundedCornerShape(6.dp)
  val accent = shadeColor(J3Palette.accent)
  val button = @Composable {
    Text(
      words, color = shadeColor(if (primary) J3Palette.onAccent else J3Palette.text), maxLines = 1, softWrap = false,
      modifier = Modifier.alpha(if (enabled) 1f else 0.45f).clip(shape).then(if (primary) Modifier.background(accent, shape) else Modifier)
        .border(1.dp, if (primary) accent else shadeColor(J3Palette.strongLine), shape).clickable(enabled = enabled, role = Role.Button, onClick = press)
        .padding(horizontal = 10.dp, vertical = 3.dp),
    )
  }
  if (tip == null) button() else org.jetbrains.jewel.ui.component.Tooltip(tooltip = { Text(tip) }) { button() }
}

/**
 * One agent as the board `Agents` draws it: its letter mark (20 px, corners of 5, the letter in dark ink on the
 * agent's colour; no vendor's logo), its name over its words in the colour of its state, its controls (a button,
 * or a link to the vendor's page), and the `Show in pickers` switch. 8 by 12 around the row.
 */
@Composable
internal fun AgentRow(row: AgentsPageRow, editable: Boolean, press: (AgentButton) -> Unit, flip: () -> Unit) {
  Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(20.dp).background(Color(0xFF000000 or row.mark.back), RoundedCornerShape(5.dp)).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
      Text(row.mark.letter, color = Color(0xFF000000 or row.mark.fore), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
    Column(Modifier.weight(1f)) {
      Text(row.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
      RowWords(row)
      row.extraLine?.let { Text(it, color = shadeColor(J3Palette.dim), fontSize = 12.sp) }
      row.source?.let { SourceLineText(it) }
    }
    // Looking at a page and opening one is always possible; what changes the settings waits until they were read.
    for (action in row.actions) {
      val enabled = editable || action.link || action.button == AgentButton.RETRY
      if (action.link) {
        val link = @Composable {
          Text(
            action.label, color = shadeColor(J3Palette.blue), maxLines = 1, softWrap = false,
            style = androidx.compose.ui.text.TextStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline),
            modifier = Modifier.alpha(if (action.enabled) 1f else 0.45f).clickable(enabled = action.enabled, role = Role.Button) { press(action.button) }
              .semantics { action.tip?.let { contentDescription = action.label + ". " + it } },
          )
        }
        if (action.tip != null) org.jetbrains.jewel.ui.component.Tooltip(tooltip = { Text(action.tip) }) { link() } else link()
      }
      else RowButton(action.label, enabled = enabled && action.enabled, primary = action.primary, tip = action.tip) { press(action.button) }
    }
    row.switch?.let { PageSwitch(it.on, SHOW_IN_PICKERS_LABEL + " " + row.name, enabled = it.enabled && editable, flip = flip) }
  }
}

private const val SHOW_IN_PICKERS_LABEL = j3.agents.SHOW_IN_PICKERS

/**
 * The words of a row in the colour of its state, its [AgentsPageRow.strong] end bold in the text's colour (a newer
 * version, as the board `Updates` draws it), and [AgentsPageRow.wordsTip] under the pointer.
 */
@Composable
private fun RowWords(row: AgentsPageRow) {
  val strong = row.strong?.takeIf { row.words.endsWith(it) }
  val text = androidx.compose.ui.text.buildAnnotatedString {
    append(if (strong == null) row.words else row.words.removeSuffix(strong))
    if (strong != null) withStyle(androidx.compose.ui.text.SpanStyle(color = shadeColor(J3Palette.text), fontWeight = FontWeight.SemiBold)) { append(strong) }
  }
  val words = @Composable {
    Text(text, color = toneColor(row.tone), fontSize = 12.sp, fontFamily = if (row.mono) FontFamily.Monospace else null, maxLines = 2, overflow = TextOverflow.Ellipsis)
  }
  if (row.wordsTip == null) words() else org.jetbrains.jewel.ui.component.Tooltip(tooltip = { Text(row.wordsTip) }) { words() }
}

/** The dim line of where a newest version came from; a press on the place opens its whole address in the browser. */
@Composable
private fun SourceLineText(line: SourceLine) {
  val blue = shadeColor(J3Palette.blue)
  val text = androidx.compose.ui.text.buildAnnotatedString {
    append(line.before)
    if (line.place != null && line.address != null) {
      val address = line.address
      withLink(androidx.compose.ui.text.LinkAnnotation.Clickable(tag = address, linkInteractionListener = { com.intellij.ide.BrowserUtil.browse(address) })) {
        withStyle(androidx.compose.ui.text.SpanStyle(color = blue)) { append(line.place) }
      }
    }
    else if (line.place != null) append(line.place)
    append(line.after)
  }
  Text(text, color = shadeColor(J3Palette.dim), fontSize = 12.sp, modifier = Modifier.semantics {
    line.address?.let { contentDescription = line.before + line.place + line.after + ". Open " + it }
  })
}

/** A warning that stays until it is closed. */
@Composable
private fun WarningRow(text: String, onDismiss: () -> Unit) {
  val amber = shadeColor(J3Palette.amber)
  Row(
    Modifier.fillMaxWidth().background(amber.copy(alpha = 0.07f), RoundedCornerShape(8.dp)).border(1.dp, amber.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
      .padding(horizontal = 10.dp, vertical = 6.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(text, modifier = Modifier.weight(1f))
    OutlinedButton(onClick = onDismiss) { Text("Dismiss") }
  }
}

/** What the Agents page can do: [press] is a control of an agent's row, [flip] its `Show in pickers` switch. */
internal class AgentsPageActions(
  val press: (AgentsPageRow, AgentButton) -> Unit, val add: () -> Unit, val dismiss: () -> Unit, val flip: (AgentsPageRow) -> Unit = {},
  /** `Check again`: the agents are looked at again, and their places asked anew. */
  val checkAgain: () -> Unit = {},
  /** A press of `Look for new versions of agents`. */
  val flipLook: (Boolean) -> Unit = {},
  /** A press of `Look for new versions of j3`. */
  val flipJ3Look: (Boolean) -> Unit = {},
)

/**
 * The agents of the page, as the board `Settings` draws them: the warning about agents that were taken out, the
 * built-in agents and then the user's in one frame (a 1 px line, corners of 10, a line between two rows), and
 * `Add agent…` under it. The page's title and the line beside it are the window's.
 */
@Composable
internal fun AgentsPageContent(
  rows: List<AgentsPageRow>, dropped: Int, actions: AgentsPageActions,
  /** The settings can be changed: false until they were read, when a change would not be kept. */
  editable: Boolean = true,
  /** Told the height the content needs, in pixels of the Compose root, whenever it changes. */
  measured: (Int) -> Unit = {},
  /** `Reviewer`: the choices by id (null: Automatic) and name, the one picked, and what a press picks. Null: no such row. */
  reviewer: Triple<List<Pair<String?, String>>, String?, (String?) -> Unit>? = null,
  /** `Threads may message each other`, one row per project, and what a press sets. Empty: no such rows. */
  talk: List<TalkRow> = emptyList(),
  pickTalk: (TalkRow, TalkSetting, j3.talk.Level) -> Unit = { _, _, _ -> },
  /** The line about folders of the PATH that were passed over ([j3.agents.pathSkipLine]); null: no line. */
  pathSkip: String? = null,
  /** `Look for new versions of agents`: on or off. Null: no such row. */
  look: Boolean? = null,
  /** `Look for new versions of j3` (issue #18): on or off. Null: no such row. */
  j3Look: Boolean? = null,
) {
  val line = shadeColor(FRAME_LINE)
  Column(
    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).onSizeChanged { measured(it.height) }.padding(bottom = 4.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    if (dropped > 0) WarningRow(droppedAgentWarning(dropped)) { actions.dismiss() }
    val frame = RoundedCornerShape(10.dp)
    Column(Modifier.fillMaxWidth().clip(frame).border(1.dp, line, frame)) {
      // The head of the switches' column, at the right over them.
      // `Check again` at the left of the head, the head of the switches' column at the right over them.
      Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        if (look != null) {
          Text(
            CHECK_AGAIN, color = shadeColor(J3Palette.blue), fontSize = 12.sp, maxLines = 1, softWrap = false,
            modifier = Modifier.clickable(role = Role.Button, onClick = actions.checkAgain),
          )
        }
        Box(Modifier.weight(1f))
        Text(j3.agents.SHOW_IN_PICKERS, color = shadeColor(J3Palette.dim), fontSize = 12.sp, maxLines = 1, softWrap = false)
      }
      for (row in rows) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(line))
        AgentRow(row, editable, press = { actions.press(row, it) }, flip = { actions.flip(row) })
      }
      if (look != null) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(line))
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
          Column(Modifier.weight(1f)) {
            Text(LOOK_SETTING)
            Text(switchNote(j3.agents.NEWEST_HOSTS), color = shadeColor(J3Palette.dim), fontSize = 12.sp)
          }
          PageSwitch(look, LOOK_SETTING, enabled = editable, flip = { actions.flipLook(!look) })
        }
      }
      if (j3Look != null) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(line))
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
          Column(Modifier.weight(1f)) {
            Text(J3_VERSIONS_SETTING)
            Text(j3VersionsNote(j3.update.GITHUB_API_HOST), color = shadeColor(J3Palette.dim), fontSize = 12.sp)
          }
          PageSwitch(j3Look, J3_VERSIONS_SETTING, enabled = editable, flip = { actions.flipJ3Look(!j3Look) })
        }
      }
    }
    pathSkip?.let { PathSkipLine(it) }
    Row { RowButton("Add agent…", enabled = editable, press = actions.add) }
    reviewer?.let { (choices, picked, pick) -> ReviewerRow(choices, picked, editable, pick) }
    if (talk.isNotEmpty()) TalkRows(talk, pickTalk)
  }
}

/** The line about folders of the PATH that j3 passed over, as board `PathSkip` draws it: dim, 12, with a mark of information. */
@Composable
private fun PathSkipLine(text: String) {
  Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Text("ⓘ", color = shadeColor(J3Palette.dim), fontSize = 12.sp, modifier = Modifier.width(16.dp).clearAndSetSemantics {})
    Text(text, color = shadeColor(J3Palette.dim), fontSize = 12.sp, modifier = Modifier.weight(1f))
  }
}

/** For dev runs: a PATH whose passed-over folders the page names instead of the agents' own. Only the line reads it. */
internal object PathSkipDev {
  @Volatile var path: String? = null
}

/** One project's `Threads may message each other`: its path, its name as shown, and its level now. */
internal data class TalkRow(
  val project: String, val name: String, val level: j3.talk.Level, val start: j3.talk.Level = j3.talk.Level.ASK,
  /** False when j3 could not read talk.json: both levels then show Off, and the rows say why. */
  val readable: Boolean = true,
  /** The settings of this row whose last press was not stored. */
  val notStored: Set<TalkSetting> = emptySet(),
)

internal const val TALK_UNREADABLE_MESSAGE = "j3 cannot read its settings file, so threads may not message each other."
internal const val TALK_UNREADABLE_START = "j3 cannot read its settings file, so threads may not start threads."
internal const val TALK_NOT_STORED = "Not stored: j3 could not write its settings file."

/** What a [setting] of [row] says in place of an ordinary Off: the file cannot be read, or the last press was not stored. Null for nothing. */
internal fun talkWarning(row: TalkRow, setting: TalkSetting): String? = when {
  !row.readable -> if (setting == TalkSetting.START) TALK_UNREADABLE_START else TALK_UNREADABLE_MESSAGE
  setting in row.notStored -> TALK_NOT_STORED
  else -> null
}

/**
 * The rows of `Threads may message each other` and `Threads may start threads`, read off the UI thread. Presses are
 * stored one after another in the order they were made, so the last press is what the file keeps; after each the
 * rows are read again, and a press that was not stored stays marked on its row until a press of that row is stored.
 */
internal class TalkSettings(
  private val scope: kotlinx.coroutines.CoroutineScope,
  private val projects: () -> List<String>,
  private val store: () -> j3.talk.TalkStore = { j3.talk.TalkStore() },
  private val io: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO,
  private val write: (j3.talk.TalkStore, TalkRow, TalkSetting, j3.talk.Level) -> Boolean = ::storeTalkPick,
) {
  private val _rows = kotlinx.coroutines.flow.MutableStateFlow(emptyList<TalkRow>())
  val rows: kotlinx.coroutines.flow.StateFlow<List<TalkRow>> = _rows
  /** How many presses were handled: for tests. */
  private val _handled = kotlinx.coroutines.flow.MutableStateFlow(0)
  val handled: kotlinx.coroutines.flow.StateFlow<Int> = _handled
  private class Press(val row: TalkRow, val setting: TalkSetting, val level: j3.talk.Level)
  private val presses = kotlinx.coroutines.channels.Channel<Press>(kotlinx.coroutines.channels.Channel.UNLIMITED)
  /** Each project and setting whose last press was not stored. Only the one worker below reads and writes it. */
  private val failed = HashSet<Pair<String, TalkSetting>>()

  init {
    // One worker: the first read, then each press in turn.
    scope.launch(io) {
      reread()
      for (press in presses) {
        val kept = write(store(), press.row, press.setting, press.level)
        // Only a stored press of the same project and setting takes its mark away.
        if (kept) failed -= press.row.project to press.setting else failed += press.row.project to press.setting
        reread()
        _handled.update { it + 1 }
      }
    }
  }

  fun pick(row: TalkRow, setting: TalkSetting, level: j3.talk.Level) {
    presses.trySend(Press(row, setting, level))
  }

  private fun reread() {
    _rows.value = talkRowsOf(projects(), store()).map { row -> row.copy(notStored = failed.filter { it.first == row.project }.mapTo(HashSet()) { it.second }) }
  }
}

/** The two settings of a project's rows: `Threads may message each other` and `Threads may start threads` (#25). */
internal enum class TalkSetting { MESSAGE, START }

/**
 * The rows of [projects] as [store] holds them now: the level of messaging, and that of starting ([j3.talk.TalkStore.startLevel]:
 * Ask each time where the file names no level). A file that cannot be read shows both off. Reads the file: not on the UI thread.
 */
internal fun talkRowsOf(projects: List<String>, store: j3.talk.TalkStore): List<TalkRow> {
  val now = store.levelsNow()
  return projects.map { project ->
    if (now == null) TalkRow(project, j3.talk.projectName(project), j3.talk.Level.OFF, j3.talk.Level.OFF, readable = false)
    else TalkRow(project, j3.talk.projectName(project), now.levels[project] ?: j3.talk.Level.OFF, now.starts[project] ?: j3.talk.Level.ASK)
  }
}

/** Stores the press on a segment of [row]: each setting writes only its own map. False when it was not kept. Writes the file: not on the UI thread. */
internal fun storeTalkPick(store: j3.talk.TalkStore, row: TalkRow, setting: TalkSetting, level: j3.talk.Level): Boolean = when (setting) {
  TalkSetting.MESSAGE -> store.setLevel(row.project, level)
  TalkSetting.START -> store.setStartLevel(row.project, level)
}

/**
 * The projects the setting is shown for: those of [threads] that are no scratch, the most recently used first, at
 * most [max]. A project's setting is kept by j3 per project path ([j3.talk.TalkStore]).
 */
internal fun talkProjects(threads: List<j3.threads.J3Thread>, max: Int = 6): List<String> =
  threads.filter { !j3.threads.Scratch.isScratch(it.projectPath) }.sortedByDescending { it.updatedAt }.map { it.projectPath }.distinct().take(max)

/**
 * `Threads may message each other` as the board `Talk` (5) draws it: per project, the project's name and that j3
 * keeps it on this Mac, when a level takes effect ([j3.talk.TALK_WHEN]), `Off | Ask each time | Allowed` as segments,
 * and the line of limits under the rows. Under it `Threads may start threads` (#25, frame 4) with its own line and the
 * same segments. Stored at the press: a level starts nothing, and only a session that starts afterwards gets the
 * tools; Off refuses every call at once.
 */
@Composable
private fun TalkRows(rows: List<TalkRow>, pick: (TalkRow, TalkSetting, j3.talk.Level) -> Unit) {
  // Frame 4 of #25: each setting a card of its own, 12 between the cards.
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    for (row in rows) {
      TalkCard(row.level, talkWarning(row, TalkSetting.MESSAGE), { pick(row, TalkSetting.MESSAGE, it) }) {
        Text(j3.talk.TALK_SETTING)
        Text("${row.name} · ${j3.talk.TALK_KEPT}", color = shadeColor(J3Palette.dim), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(j3.talk.TALK_WHEN, color = shadeColor(J3Palette.dim), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      TalkCard(row.start, talkWarning(row, TalkSetting.START), { pick(row, TalkSetting.START, it) }) {
        Text(j3.talk.START_SETTING)
        Text(j3.talk.START_SETTING_LINE, color = shadeColor(J3Palette.dim), fontSize = 12.sp)
      }
    }
    Text(j3.talk.TALK_LIMITS_LINE, color = shadeColor(J3Palette.dim), fontSize = 12.sp)
  }
}

/**
 * A settings card of the design system: 1 px `border-strong`, corners of `radius-card`, 16 inside, the words and
 * the segments 16 apart. A [warning] (the file cannot be read, or the press was not stored) is a line of its own under the words.
 */
@Composable
private fun TalkCard(chosen: j3.talk.Level, warning: String?, pick: (j3.talk.Level) -> Unit, words: @Composable () -> Unit) {
  val shape = RoundedCornerShape(6.dp)
  Row(
    Modifier.fillMaxWidth().border(1.dp, shadeColor(J3Palette.borderStrong), shape).padding(16.dp),
    horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      words()
      warning?.let { Text(it, color = shadeColor(J3Palette.stateAmber), fontSize = 12.sp) }
    }
    TalkSegments(chosen, pick)
  }
}

const val REVIEWER_SETTING = "Reviewer"
const val REVIEWER_NOTE = "Runs only when you press Review. Automatic picks a ready agent other than the thread's own."

/**
 * `Off | Ask each time | Allowed` as the design system's segmented control: `border-strong` round it and between the
 * segments, corners of `radius-control`, the chosen one on `selection` with 1 px of `accent` inside; each a radio button with its words.
 */
@Composable
private fun TalkSegments(chosen: j3.talk.Level, pick: (j3.talk.Level) -> Unit) {
  val shape = RoundedCornerShape(4.dp)
  val edge = shadeColor(J3Palette.borderStrong)
  Row(Modifier.clip(shape).border(1.dp, edge, shape).height(androidx.compose.foundation.layout.IntrinsicSize.Min).selectableGroup()) {
    j3.talk.Level.entries.forEachIndexed { i, level ->
      if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(edge))
      Text(level.label, maxLines = 1, softWrap = false,
           modifier = Modifier.then(if (level == chosen) Modifier.background(shadeColor(J3Palette.selection)).border(1.dp, shadeColor(J3Palette.accent)) else Modifier)
             .selectable(selected = level == chosen, role = Role.RadioButton) { pick(level) }.padding(horizontal = 12.dp, vertical = 2.dp))
    }
  }
}

/** The choices of `Reviewer`: Automatic, then each agent j3 has but the Replay agent, by id and name. */
fun reviewerChoices(agents: List<Pair<String, String>>): List<Pair<String?, String>> =
  listOf<Pair<String?, String>>(null to "Automatic") + agents.filter { it.first != "replay" }.map { it.first to it.second }

/** `Reviewer` as the board `ReviewButton` draws it under Settings › Agents: its name, the line under it, and the choices as segments. */
@Composable
private fun ReviewerRow(choices: List<Pair<String?, String>>, picked: String?, editable: Boolean, pick: (String?) -> Unit) {
  val line = shadeColor(FRAME_LINE)
  val frame = RoundedCornerShape(10.dp)
  Row(
    Modifier.fillMaxWidth().clip(frame).border(1.dp, line, frame).padding(horizontal = 12.dp, vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      Text(REVIEWER_SETTING)
      Text(REVIEWER_NOTE, color = shadeColor(J3Palette.dim), fontSize = 12.sp)
    }
    val shape = RoundedCornerShape(6.dp)
    Row(Modifier.clip(shape).border(1.dp, shadeColor(J3Palette.strongLine), shape).height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
      choices.forEachIndexed { i, (id, name) ->
        if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(shadeColor(J3Palette.strongLine)))
        Text(name, maxLines = 1, softWrap = false,
             modifier = Modifier.then(if (id == picked) Modifier.background(shadeColor(J3Palette.selection)) else Modifier)
               .clickable(enabled = editable, role = androidx.compose.ui.semantics.Role.RadioButton) { pick(id) }.padding(horizontal = 10.dp, vertical = 2.dp))
      }
    }
  }
}

/** The form for a custom agent: a name and a command line. It shows the words that will run, and runs nothing. */
internal class CustomAgentDialog(parent: JComponent?, private val taken: Set<String>, private val editing: CustomAgent?) :
  DialogWrapper(null, parent, true, IdeModalityType.IDE) {
  private val name = JBTextField(editing?.name.orEmpty(), 32)
  private val command = JBTextField(editing?.let { commandLineText(it.command) }.orEmpty(), 32)
  private val words = JTextArea(4, 32).apply {
    isEditable = false
    isOpaque = false
    font = com.intellij.util.ui.JBFont.create(java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, font.size))
  }

  /** The agent of the form, once it was accepted. */
  var agent: CustomAgent? = null
    private set

  init {
    title = if (editing == null) "Add Agent" else "Edit Agent"
    command.document.addDocumentListener(object : DocumentListener {
      override fun insertUpdate(e: DocumentEvent) = showWords()
      override fun removeUpdate(e: DocumentEvent) = showWords()
      override fun changedUpdate(e: DocumentEvent) = showWords()
    })
    showWords()
    init()
  }

  private fun showWords() {
    words.text = argumentLines(command.text)?.joinToString("\n")?.ifEmpty { "Nothing yet." } ?: UNCLOSED_QUOTE
  }

  internal fun form(): DialogPanel = panel {
    row("Name:") { cell(name).align(AlignX.FILL) }
    row("Command:") { cell(command).align(AlignX.FILL).comment(COMMAND_NOTE, 60) }
    row("Runs as:") { cell(words).align(AlignX.FILL).comment("Each line is one word handed to the system. No shell reads the command.", 60) }
  }

  override fun createCenterPanel(): JComponent = form()

  override fun getPreferredFocusedComponent(): JComponent = name

  private fun entry(): AgentEntry = customAgentEntry(name.text, command.text, taken, editing?.id)

  override fun doValidate(): ValidationInfo? {
    // Nothing is said about a form that is still empty.
    if (name.text.isBlank() && command.text.isBlank()) return null
    return (entry() as? AgentEntry.Problem)?.let { ValidationInfo(it.text, if (name.text.isBlank()) name else command) }
  }

  override fun doOKAction() {
    when (val entry = entry()) {
      is AgentEntry.Ok -> {
        agent = entry.agent
        super.doOKAction()
      }
      is AgentEntry.Problem -> setErrorText(entry.text, if (name.text.isBlank()) name else command)
    }
  }
}

/**
 * `Configure <name>` for a built-in agent: where its vendor's program is, `Check Again`, and `Sign In…` while the
 * agent is not known to be signed in. An empty field is the program found on `PATH`, which the line under it names.
 * [check] asks about the agent again with what the field holds; [signIn] opens the terminal, or is null when there
 * is nothing to sign in with.
 */
internal class ConfigureAgentDialog(
  parent: JComponent?, name: String, located: String?, private val foundOnPath: String?,
  private val check: (String?) -> Unit, private val signIn: (() -> Unit)?,
) : DialogWrapper(null, parent, true, IdeModalityType.IDE) {
  private val program = com.intellij.openapi.ui.TextFieldWithBrowseButton().apply {
    text = located.orEmpty()
    addBrowseFolderListener(null, com.intellij.openapi.fileChooser.FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor().withTitle("Locate the Program"))
  }

  /** What the field held when the dialog was accepted: the located program, or null for the one on `PATH`. */
  var located: String? = located
    private set

  init {
    title = "Configure $name"
    init()
  }

  private fun typed(): String? = program.text.trim().ifEmpty { null }

  internal fun form(): DialogPanel = panel {
    row("Program:") {
      cell(program).align(AlignX.FILL).comment(foundOnPath?.let { "Found on PATH: $it" } ?: "Not found on PATH. Give the whole path of the program.", 60)
    }
    row {
      button("Check Again") { if (doValidate() == null) check(typed()) }
      signIn?.let { open -> button("Sign In…") { open() } }
    }
  }

  override fun createCenterPanel(): JComponent = form()

  override fun getPreferredFocusedComponent(): JComponent = program.textField

  override fun doValidate(): ValidationInfo? = typed()?.let { programProblem(it) }?.let { ValidationInfo(it, program.textField) }

  override fun doOKAction() {
    val problem = doValidate()
    if (problem != null) {
      setErrorText(problem.message, program.textField)
      return
    }
    located = typed()
    super.doOKAction()
  }
}

/** What the Agents page holds until it is applied: the agents the user added, and the programs the user located. */
internal data class AgentsEdited(val custom: List<CustomAgent>, val programs: List<AgentProgram>)

/**
 * The page "Agents": every agent with its vendor's program, its sign-in and what can be done about it. [dropped]
 * gives the number of the agents that were taken out of the settings for a key in their command; one warning says
 * so, and the user can close it. What is no setting acts at once: Check Again, Sign In…, How to install.
 */
internal class J3AgentsConfigurable(
  private val dropped: () -> Int = { 0 },
  /** Told that the user closed the warning. */
  private val dismissed: () -> Unit = {},
  private val project: com.intellij.openapi.project.Project? = null,
) : SearchableConfigurable, com.intellij.openapi.options.Configurable.NoScroll {
  private val service = J3SettingsService.getInstance()
  private val statesService = AgentStatesService.getInstance()
  private val states = statesService.states
  private val model = PageModel({ service.values.value.let { AgentsEdited(it.customAgents, it.agentPrograms) } }, { service.isLoaded }) { held ->
    service.change { it.copy(customAgents = held.custom, agentPrograms = held.programs) }
  }
  private val edited = mutableStateOf(model.edited)
  private val warnings = mutableStateOf(0)
  private val loaded = mutableStateOf(service.isLoaded)
  private var open = false
  private var component: JComponent? = null

  override fun getId(): String = SettingsPage.AGENTS.id

  override fun getDisplayName(): String = SettingsPage.AGENTS.title

  private fun set(held: AgentsEdited) {
    model.edited = held
    edited.value = model.edited
    // The programs the page holds are the ones an agent is looked for with, while the page is open.
    statesService.held = model.edited.programs.takeIf { model.isModified }
  }

  private fun form(agent: CustomAgent?) {
    val taken = (AgentDefinitions.all().map { it.id } + model.edited.custom.map { it.id }).toSet()
    val dialog = CustomAgentDialog(component, taken, agent)
    if (dialog.showAndGet()) dialog.agent?.let { set(model.edited.copy(custom = editedAgents(model.edited.custom, it))) }
  }

  /** Takes [path] as the program of the agent [id] (null for the one on `PATH`): a held edit, and the agent is asked again at once with it. */
  private fun locate(id: String, path: String?) {
    set(model.edited.copy(programs = withProgramOf(model.edited.programs, id, path)))
    states.refresh(id, anew = true)
    // The place of the new program is asked once its check ended.
    AgentVersionsService.getInstance().lookWhenChecked(states, listOf(id))
  }

  private fun press(row: AgentsPageRow, button: AgentButton) {
    // The entry the row stands for, by the id the row has ([agentsShown]): never an entry for a built-in agent's row.
    val custom = customOf(model.edited.custom, row.id)
    when (button) {
      AgentButton.SIGN_IN, AgentButton.TRY_AGAIN -> SignInTerminal.open(project, component, row.id, row.name)
      AgentButton.REMOVE -> if (custom != null) set(model.edited.copy(custom = model.edited.custom.filterNot { it === custom }))
      AgentButton.INSTALL, AgentButton.UPDATE -> installPage(row.id)?.let { com.intellij.ide.BrowserUtil.browse(it) }
      AgentButton.RUN_UPDATE, AgentButton.CHECK_FOR_UPDATES -> {
        // The program the row found and named in the button's tip: the one that updates itself.
        val cli = states.clis.value[row.id]?.takeIf { it.updates } ?: return
        val program = cli.path ?: return
        // What j3 knew when the window opened: the facts over its terminal, and the version the place named.
        val known = AgentVersionsService.getInstance().versions.newest.value[row.id]?.takeIf { it.program == program && J3SettingsService.getInstance().values.value.agentVersionLook }
        val facts = j3.agents.updateFacts(row.name, program, System.getProperty("user.home"), cli.version, known)
        val wanted = known?.version?.takeIf { known.place != null && !known.failed }
        AgentUpdatesService.getInstance().start(project, component, row.id, row.name, program, cli.version, facts, wanted) { workingThreads(row.id) }
      }
      AgentButton.OPEN_TERMINAL -> AgentUpdatesService.getInstance().open(component, row.id)
      // A press for this agent: its program is started and asked who it is.
      AgentButton.RETRY -> states.refresh(row.id, anew = true, handshake = true)
      AgentButton.LOCATE -> {
        val descriptor = com.intellij.openapi.fileChooser.FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor().withTitle("Locate ${row.name}")
        val file = com.intellij.openapi.fileChooser.FileChooser.chooseFile(descriptor, component, project, null) ?: return
        val problem = programProblem(file.path)
        // A file that cannot be the program is refused with the reason, and nothing is held.
        if (problem != null) com.intellij.openapi.ui.Messages.showErrorDialog(component, problem, "Locate ${row.name}") else locate(row.id, file.path)
      }
      AgentButton.CONFIGURE -> {
        if (custom != null) return form(custom)
        if (cliName(row.id) == null) return
        val state = (states.checks.value[row.id] as? AgentCheck.Known)?.state
        val found = states.clis.value[row.id]?.takeIf { !it.located }?.path?.let { shortPath(it, System.getProperty("user.home")) }
        val signIn = row.id.takeIf { state?.signedIn != true && SignInTerminal.offered(it) }
        val dialog = ConfigureAgentDialog(
          component, row.name, programOf(model.edited.programs, row.id), found,
          check = { typed ->
            // Checked with what the field holds now; held only when the dialog is accepted.
            statesService.held = withProgramOf(model.edited.programs, row.id, typed)
            states.refresh(row.id, anew = true, handshake = true)
            // Its models too, at once (part 46), only of an agent whose check leaves no history. A check starts the
            // stored program: only when the field holds that one, so that no list is kept for another program.
            if (programOf(withProgramOf(model.edited.programs, row.id, typed), row.id) == programOf(J3SettingsService.getInstance().values.value.agentPrograms, row.id)) {
              j3.sessions.ThreadSessions.getInstance().modelChecks.request(row.id, again = true)
            }
          },
          // With the program that is stored: the terminal is the user's own, and a held edit is not theirs yet.
          signIn = signIn?.let { id -> { SignInTerminal.open(project, component, id, row.name) } },
        )
        if (dialog.showAndGet()) locate(row.id, dialog.located)
        else {
          // What Check Again looked with is not held: the agent is asked with the page's own programs again.
          statesService.held = model.edited.programs.takeIf { model.isModified }
          states.refresh(row.id, anew = true)
        }
      }
    }
  }

  override fun createComponent(): JComponent {
    if (!open) {
      open = true
      warnings.value = dropped()
      loaded.value = service.isLoaded
      // The file may be read after the page opened. Until then nothing of the page can be changed.
      service.whenLoaded {
        loaded.value = true
        if (open && model.follow()) edited.value = model.edited
        if (open) warnings.value = dropped()
      }
      // Looked at when the page opens: nothing of an agent is started in its agent mode. Never on a timer.
      states.refresh()
      AgentUpdatesService.getInstance().forgetEnded()
      // The places of the agents are asked once their programs are known; the page does not wait for them.
      AgentVersionsService.getInstance().lookWhenChecked(states, j3.agents.AGENT_CATALOG.map { it.id })
    }
    val actions = AgentsPageActions(
      press = ::press, add = { form(null) },
      dismiss = {
        warnings.value = 0
        dismissed()
      },
      // Stored at the press, as Reviewer is: the switch starts nothing, it only says which agents the pickers list.
      flip = { row -> service.change { it.copy(hiddenAgents = flipped(it.hiddenAgents, row.id)) } },
      checkAgain = {
        // A new version on the disk changes the answer: the programs are looked at again, then the places asked anew.
        states.refresh(anew = true)
        AgentVersionsService.getInstance().lookWhenChecked(states, j3.agents.AGENT_CATALOG.map { it.id }, anew = true)
      },
      // Stored at the press, as the fetch of Settings › Git: off asks nobody from now on and forgets what was said.
      flipLook = { on ->
        service.change { it.copy(agentVersionLook = on) }
        val versions = AgentVersionsService.getInstance()
        if (on) versions.lookWhenChecked(states, j3.agents.AGENT_CATALOG.map { it.id }) else versions.versions.forget()
      },
      // Stored at the press. It starts nothing: Check for Updates reads it at each press.
      flipJ3Look = { on -> service.change { it.copy(j3VersionLook = on) } },
    )
    org.jetbrains.jewel.foundation.enableNewSwingCompositing()
    val home = System.getProperty("user.home")
    return j3.ui.j3ComposePanel {
      val checks by states.checks.collectAsState()
      val clis by states.clis.collectAsState()
      val signIns by statesService.signIns.collectAsState()
      val updates by AgentUpdatesService.getInstance().updates.collectAsState()
      val newest by AgentVersionsService.getInstance().versions.newest.collectAsState()
      // `checked … ago` is said anew each minute while the page is open; nothing is read for it.
      val now by androidx.compose.runtime.produceState(System.currentTimeMillis()) {
        while (true) {
          kotlinx.coroutines.delay(60_000)
          value = System.currentTimeMillis()
        }
      }
      // The working threads of each agent, counted again whenever a thread changes: Update waits for them.
      val working = androidx.compose.runtime.produceState(workingByAgent()) {
        j3.sessions.ThreadSessions.getInstance().store.changes.collect { value = workingByAgent() }
      }.value
      // The agents as they are set up now, and the user's as the page holds them: one that was added or taken out
      // on the page shows so at once, and is an agent once the page was applied.
      val revision by AgentDefinitions.revision.collectAsState()
      val held = edited.value
      val stored by J3SettingsService.getInstance().values.collectAsState()
      val hidden = stored.hiddenAgents.toSet()
      val lookOn = stored.agentVersionLook
      val shown = revision.let { agentsShown(AgentDefinitions.all().map { AgentShown(it.id, it.name, it.custom?.command) }, held.custom) }
      val rows = pageRows(shown, j3.agents.AGENT_CATALOG) { agent ->
        val entry = j3.agents.AGENT_CATALOG.firstOrNull { it.id == agent.id && agent.command == null }
        if (entry != null) {
          val cli = clis[agent.id]
          val known = newest[agent.id]?.takeIf { cli?.path != null && it.program == cli.path }
          return@pageRows catalogPageRow(
            entry, agent.name, checks[agent.id], cli, hidden, after = signIns[agent.id], update = updates[agent.id], working = working[agent.id] ?: 0, home = home,
            offer = offerOf(cli, newest[agent.id], lookOn), newest = known,
          ).let { row -> row.copy(source = sourceLine(known, lookOn, now, home).takeIf { updates[agent.id] !is UpdateRun.Running }) }
        }
        // An agent of the page that is not set up yet was never asked about: its program is looked for when the page is applied.
        val check = checks[agent.id] ?: AgentCheck.Known(j3.agents.AgentState(true, null, null, "")).takeIf { agent.command != null }
        pageRowOf(agentRow(agent, check, clis[agent.id], home, after = signIns[agent.id]), hidden)
      }
      // Stored at the press: a choice of who reviews starts nothing, and a review starts only on a press of Review.
      // The agents that can run, as the pickers list them, and the one picked whatever it is.
      val reviewers = pickerChoices(AgentDefinitions.all().filter { it.custom == null }.map { it.id to it.name }, checks, hidden, stored.reviewerAgent).first
      val reviewer = Triple(reviewerChoices(reviewers), stored.reviewerAgent) { id: String? ->
        J3SettingsService.getInstance().change { it.copy(reviewerAgent = id) }
      }
      // Read off the UI thread when the page opens, and again after each press, stored in the order of the presses: what the file holds is what is shown.
      val talkScope = androidx.compose.runtime.rememberCoroutineScope()
      val talk = androidx.compose.runtime.remember {
        TalkSettings(talkScope, { talkProjects(j3.projects.shownThreads(j3.sessions.ThreadSessions.getInstance().store.list())) })
      }
      val talkRows by talk.rows.collectAsState()
      // The agents' PATH is read off the UI thread when the page opens: the login shell's answer may wait.
      val pathSkip = androidx.compose.runtime.produceState<String?>(null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
          j3.agents.pathSkipLine(j3.agents.skippedPathEntries(PathSkipDev.path ?: j3.agents.agentEnv()["PATH"], home), home)
        }
      }.value
      AgentsPageContent(rows, warnings.value, actions, editable = loaded.value, measured = ::fit, reviewer = reviewer, talk = talkRows, pathSkip = pathSkip, look = lookOn, j3Look = stored.j3VersionLook, pickTalk = talk::pick)
    }.also {
      // As high as its rows until they were measured; the section below follows 18 under them ([J3AgentsSection]).
      it.preferredSize = java.awt.Dimension(560, 200)
      component = it
      AgentsPageSeen.panel = java.lang.ref.WeakReference(it)
    }
  }

  /** How many threads of [agentId] are working now: in a turn, or waiting on the user in one. */
  private fun workingThreads(agentId: String): Int = workingByAgent()[agentId] ?: 0

  /**
   * The page is as high as its rows, so that what is under it stands right under it. [pixels] are of the Compose root.
   * The Compose density also holds the zoom of the app, and the panel counts the screen scale only ([j3.ui.hostHeight]).
   */
  private fun fit(pixels: Int) {
    val panel = component ?: return
    val height = j3.ui.hostHeight(pixels, com.intellij.ui.scale.JBUIScale.sysScale(panel))
    AgentsPageSeen.measured = height
    if (height <= 0 || panel.preferredSize.height == height) return
    panel.preferredSize = java.awt.Dimension(560, height)
    panel.revalidate()
    panel.parent?.revalidate()
  }

  override fun isModified(): Boolean = model.isModified

  override fun apply() {
    model.apply()
    statesService.held = null
    // The agents of the settings are the agents now: each is looked for.
    states.refresh(anew = true)
  }

  /** What the page held and did not store is dropped: the agents that were looked for with it are asked again with what is stored. */
  private fun dropHeld() {
    if (statesService.held == null) return
    statesService.held = null
    states.refresh(anew = true)
  }

  override fun reset() {
    model.reset()
    edited.value = model.edited
    dropHeld()
  }

  override fun disposeUIResources() {
    open = false
    component = null
    dropHeld()
  }
}

/** By agent id, how many of its threads are working: in a turn, or waiting on the user in one. */
internal fun workingByAgent(): Map<String, Int> =
  j3.sessions.ThreadSessions.getInstance().store.list().filter { it.state == j3.threads.ThreadState.WORKING || it.state == j3.threads.ThreadState.WAITING }
    // A thread of an agent the user added that is a catalogue agent counts as that agent's: it runs its program.
    .groupingBy { j3.agents.AgentDefinitions.byId(it.agentId)?.id ?: it.agentId }.eachCount()

/** For dev runs: the height the agents of the page last said they need, and the panel they are drawn in. */
internal object AgentsPageSeen {
  @Volatile var measured: Int = -1
  @Volatile var panel: java.lang.ref.WeakReference<JComponent>? = null

  /** One line: the height measured, and the panel's height, preferred height and whether it is shown. */
  fun said(): String = panel?.get().let { "measured=$measured panel=${it?.height} preferred=${it?.preferredSize?.height} showing=${it?.isShowing}" }
}
