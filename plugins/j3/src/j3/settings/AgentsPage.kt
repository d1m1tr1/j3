package j3.settings

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.update
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import j3.agents.AgentDefinitions
import j3.ui.kit.AgentBadge
import j3.ui.kit.Kit
import j3.ui.kit.KitMenu
import j3.ui.kit.KitRadius
import j3.ui.kit.MenuItem
import j3.ui.kit.MenuTrigger
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip
import j3.ui.kit.SEGMENTED_MAX
import j3.ui.kit.Segmented
import j3.ui.kit.SettingsCard
import j3.ui.kit.SettingsRow
import j3.ui.kit.SettingsDivider
import org.jetbrains.jewel.ui.component.Text
import javax.swing.JComponent
import javax.swing.JTextArea
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/** The colour of the words under a row's name (board `Agents`): green, amber, dim or red. */
@Composable
private fun toneColor(tone: j3.agents.RowTone): Color = when (tone) {
  j3.agents.RowTone.GOOD -> Kit.colors.success
  j3.agents.RowTone.ATTENTION -> Kit.colors.warning
  j3.agents.RowTone.DIM -> Kit.colors.inkMuted
  j3.agents.RowTone.BAD -> Kit.colors.danger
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

/** The switch of the adapter that comes in the background (#111). */
val ADAPTER_SETTING: String = settingsPageWord("adapters.title")

/** The switch that keeps the computer awake (#132). */
val AWAKE_SETTING: String = settingsPageWord("awake.title")

/** The switch of what j3 says to agents about its tools (#126). */
val REMIND_SETTING: String = settingsPageWord("remind.title")

/** The switch of the suggested next message (#91), and what it says under it. */
val SUGGEST_SETTING: String = settingsPageWord("suggest.title")

/** The switch of the messages that go into Antigravity's running turn (#120). */
val STEER_ANTIGRAVITY_SETTING: String = settingsPageWord("antigravity.title")

/** The switch under it (issue #18): Check for Updates asks for j3's own newest release. */
const val J3_VERSIONS_SETTING: String = "Look for new versions of j3"

/** The dim line under `Look for new versions of j3`: the one place asked, and when. */
fun j3VersionsNote(host: String): String =
  "When you choose Check for Updates, j3 asks $host for the newest release of j3. It sends no account and no id. It never asks by itself."

/** A heading above a group of rows, as the settings pages and the welcome page write them. */
@Composable
internal fun SectionHeading(text: String) {
  Text(text, color = Kit.colors.inkMuted, style = Kit.type.secondary)
}

/** Keep the actions at the right while there is room for the name and status. Otherwise let them wrap underneath. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentRow(row: AgentsPageRow, editable: Boolean, press: (AgentButton) -> Unit, flip: () -> Unit, adapter: (AdapterLink) -> Unit = {}) {
  val room = (Kit.size.controlH * 6).dp
  Layout(
    modifier = Modifier.fillMaxWidth().padding(horizontal = S.s4, vertical = S.s1_5),
    content = {
      Row(horizontalArrangement = Arrangement.spacedBy(S.s3), verticalAlignment = Alignment.CenterVertically) {
        AgentBadge(row.id, row.name)
        Column(Modifier.weight(1f)) {
          Text(row.name, color = Kit.colors.ink, style = Kit.type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
          RowWords(row)
          row.extraLine?.let { Text(it, color = Kit.colors.inkMuted, style = Kit.type.secondary) }
          row.source?.let { SourceLineText(it) }
          row.adapter?.let { AdapterLineText(it, adapter) }
        }
      }
      FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalArrangement = Arrangement.spacedBy(S.s1)) {
        for (action in row.actions) {
          Box(Modifier.align(Alignment.CenterVertically)) {
            KitTooltip(action.tip.orEmpty(), enabled = action.tip != null) {
              // Vendor pages and retries remain available before the settings have loaded.
              if (action.link) {
                Text(
                  action.label, color = if (action.enabled) Kit.colors.link else Kit.colors.inkSubtle,
                  style = Kit.type.body.copy(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline),
                  modifier = Modifier.clickable(enabled = action.enabled, role = Role.Button) { press(action.button) }
                    .semantics { action.tip?.let { contentDescription = action.label + ". " + it } },
                )
              }
              else {
                val enabled = action.enabled && (editable || action.button == AgentButton.RETRY)
                PageButton(action.label, accent = action.primary, enabled = enabled) { press(action.button) }
              }
            }
          }
        }
        row.switch?.let {
          Box(Modifier.align(Alignment.CenterVertically)) {
            PageSwitch(it.on, SHOW_IN_PICKERS_LABEL + " " + row.name, enabled = it.enabled && editable, whyOff = it.tip, flip = flip)
          }
        }
      }
    },
  ) { children, constraints ->
    val actions = children[1].measure(constraints.copy(minWidth = 0))
    val left = constraints.maxWidth - actions.width - S.s3.roundToPx()
    val stack = actions.width > 0 && left < room.roundToPx()
    val width = if (stack || actions.width == 0) constraints.maxWidth else left
    val words = children[0].measure(constraints.copy(minWidth = width, maxWidth = width))
    val height = if (stack) words.height + S.s2.roundToPx() + actions.height else maxOf(words.height, actions.height)
    layout(constraints.maxWidth, height) {
      words.placeRelative(0, if (stack) 0 else (height - words.height) / 2)
      actions.placeRelative(constraints.maxWidth - actions.width, if (stack) height - actions.height else (height - actions.height) / 2)
    }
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
    if (strong != null) withStyle(androidx.compose.ui.text.SpanStyle(color = Kit.colors.ink, fontWeight = Kit.type.bodyStrong.fontWeight)) { append(strong) }
  }
  KitTooltip(row.wordsTip.orEmpty(), enabled = row.wordsTip != null) {
    Text(text, color = toneColor(row.tone), style = if (row.mono) Kit.type.code else Kit.type.secondary,
         maxLines = 2, overflow = TextOverflow.Ellipsis)
  }
}

/** The dim line of where a newest version came from; a press on the place opens its whole address in the browser. */
@Composable
private fun SourceLineText(line: SourceLine) {
  val blue = Kit.colors.link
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
  Text(text, color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.semantics {
    line.address?.let { contentDescription = line.before + line.place + line.after + ". Open " + it }
  })
}

/** How the adapter of the agent stands, and what can be done about it. The link is pressed also before the settings were read: it changes none. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdapterLineText(line: AdapterLine, press: (AdapterLink) -> Unit) {
  FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s1_5)) {
    val text = androidx.compose.ui.text.buildAnnotatedString {
      append(line.before)
      withStyle(androidx.compose.ui.text.SpanStyle(color = toneColor(line.tone))) { append(line.words) }
    }
    KitTooltip(line.tip.orEmpty(), enabled = line.tip != null) {
      Text(text, color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.semantics {
        line.tip?.let { contentDescription = "$text. $it" }
      })
    }
    line.link?.let { link ->
      Text(link.label, color = Kit.colors.link, style = Kit.type.secondary, modifier = Modifier.clickable(role = Role.Button) { press(link) })
    }
  }
}

/** A warning that stays until it is closed. */
@Composable
private fun WarningRow(text: String, onDismiss: () -> Unit) {
  SettingsCard {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s3), verticalAlignment = Alignment.CenterVertically) {
      Text(text, color = Kit.colors.warning, style = Kit.type.body, modifier = Modifier.weight(1f))
      PageButton("Dismiss", press = onDismiss)
    }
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
  /** A press of `Suggest the next message`. */
  val flipSuggest: (Boolean) -> Unit = {},
  /** A press of `Send messages to Antigravity while it works`. */
  val flipAntigravity: (Boolean) -> Unit = {},
  /** A press of `Download adapters in the background`. */
  val flipAdapters: (Boolean) -> Unit = {},
  /** A press of `Keep the computer awake while agents work`. */
  val flipAwake: (Boolean) -> Unit = {},
  /** A press of `Remind agents of j3’s tools`. */
  val flipRemind: (Boolean) -> Unit = {},
  /** A press of the link in the line of an adapter. */
  val adapter: (AgentsPageRow, AdapterLink) -> Unit = { _, _ -> },
)

/** The settings window supplies the page title. Keep agent rows closer together than the cards below. */
@Composable
internal fun AgentsPageContent(
  rows: List<AgentsPageRow>, dropped: Int, actions: AgentsPageActions,
  /** The settings can be changed: false until they were read, when a change would not be kept. */
  editable: Boolean = true,
  /** Told the height the content needs, in pixels of the Compose root, whenever it changes. */
  measured: (Int) -> Unit = {},
  /** `Reviewer`: the choices by id (null: Automatic) and name, the one picked, and what a press picks. Null: no such row. */
  /** `Threads may message each other`, one row per project, and what a press sets. Empty: no such rows. */
  talk: List<TalkRow> = emptyList(),
  pickTalk: (TalkRow, TalkSetting, j3.talk.Level) -> Unit = { _, _, _ -> },
  /** The line about folders of the PATH that were passed over ([j3.agents.pathSkipLine]); null: no line. */
  pathSkip: String? = null,
  /** `Look for new versions of agents`: on or off. Null: no such row. */
  look: Boolean? = null,
  /** The adapter comes in the background (#111): on or off. Null: no such row. */
  adapters: Boolean? = null,
  /** `Look for new versions of j3` (issue #18): on or off. Null: no such row. */
  j3Look: Boolean? = null,
  /** `Suggest the next message` (#91): on or off. Null: no such row. */
  suggest: Boolean? = null,
  /** It is off, and an agent of Claude Code that was started before goes on asking. */
  stillAsks: Boolean = false,
  /** `Send messages to Antigravity while it works` (#120): on or off. Null: no such row. */
  steerAntigravity: Boolean? = null,
  /** `Keep the computer awake while agents work` (#132): on or off. Null: no such card. */
  awake: Boolean? = null,
  /** It is on, and this system does not let j3 do it. */
  awakeCannot: Boolean = false,
  /** `Remind agents of j3’s tools` (#126): on or off. Null: no such row. */
  remind: Boolean? = null,
  tab: AgentTab = AgentTab.SETUP,
  /** Shows the group `Not installed` first, once. */
  toOthers: Boolean = false,
) {
  val setup = rememberScrollState()
  val updates = rememberScrollState()
  val access = rememberScrollState()
  val scroll = when (tab) {
    AgentTab.SETUP -> setup
    AgentTab.ACCESS -> access
    AgentTab.UPDATES -> updates
    AgentTab.DEFAULTS -> return
  }
  androidx.compose.runtime.key(tab) {
    Box(Modifier.fillMaxWidth()) {
      Column(
        Modifier.fillMaxWidth().padding(end = S.s3).verticalScroll(scroll).onSizeChanged { measured(it.height) }.padding(bottom = S.s1),
        verticalArrangement = Arrangement.spacedBy(S.s3),
      ) {
        when (tab) {
          AgentTab.SETUP -> AgentSetup(rows, dropped, actions, editable, look != null, pathSkip, toOthers) {
            if (awake != null) SettingsCard {
              VersionSwitch(AWAKE_SETTING, SourceLine(settingsPageWord("awake.note"), null, null, ""), awake, editable, warning = settingsPageWord("awake.cannot").takeIf { awake && awakeCannot }) { actions.flipAwake(!awake) }
              if (remind != null) {
                SettingsDivider()
                VersionSwitch(REMIND_SETTING, SourceLine(settingsPageWord("remind.note"), null, null, ""), remind, editable) { actions.flipRemind(!remind) }
              }
            }
          }
          AgentTab.UPDATES -> SettingsCard {
            if (look != null) {
              VersionSwitch(LOOK_SETTING, switchNote(j3.agents.NEWEST_HOSTS, j3.agents.THIS_MACHINE), look, editable) { actions.flipLook(!look) }
            }
            if (adapters != null) {
              if (look != null) SettingsDivider()
              VersionSwitch(ADAPTER_SETTING, SourceLine(settingsPageWord("adapters.note"), null, null, ""), adapters, editable) { actions.flipAdapters(!adapters) }
            }
            if (suggest != null) {
              if (look != null || adapters != null) SettingsDivider()
              VersionSwitch(SUGGEST_SETTING, SourceLine(listOfNotNull(settingsPageWord("suggest.note"), settingsPageWord("suggest.restart").takeIf { !suggest && stillAsks }).joinToString("\n"), null, null, ""), suggest, editable) { actions.flipSuggest(!suggest) }
            }
            if (steerAntigravity != null) {
              if (look != null || adapters != null || suggest != null) SettingsDivider()
              VersionSwitch(STEER_ANTIGRAVITY_SETTING, SourceLine(settingsPageWord("antigravity.note"), null, null, ""), steerAntigravity, editable) { actions.flipAntigravity(!steerAntigravity) }
            }
            if ((look != null || adapters != null || suggest != null || steerAntigravity != null) && j3Look != null) SettingsDivider()
            if (j3Look != null) {
              VersionSwitch(J3_VERSIONS_SETTING, SourceLine(j3VersionsNote(j3.update.GITHUB_API_HOST), null, null, ""), j3Look, editable) { actions.flipJ3Look(!j3Look) }
            }
          }
          AgentTab.ACCESS -> TalkRows(talk, pickTalk)
          AgentTab.DEFAULTS -> Unit
        }
      }
      if (scroll.maxValue > 0) {
        VerticalScrollbar(
          rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd),
          style = LocalScrollbarStyle.current.copy(
            thickness = S.s2, unhoverColor = Kit.colors.inkSubtle, hoverColor = Kit.colors.inkMuted,
          ),
        )
      }
    }
  }
}

/** The line between two rows of the list. */
@Composable
private fun SettingsDividerLine() = Box(Modifier.fillMaxWidth().height(KitSpace.stroke).background(Kit.colors.border))

@Composable
private fun AgentSetup(
  rows: List<AgentsPageRow>, dropped: Int, actions: AgentsPageActions, editable: Boolean, canCheck: Boolean, pathSkip: String?,
  toOthers: Boolean,
  /** What stands under the list. */
  under: @Composable () -> Unit,
) {
  val (installed, others) = grouped(rows)
  if (dropped > 0) WarningRow(droppedAgentWarning(dropped)) { actions.dismiss() }
  val frame = RoundedCornerShape(KitRadius.dp.card)
  Column(Modifier.fillMaxWidth().clip(frame).background(Kit.colors.surfaceIsland).border(KitSpace.stroke, Kit.colors.borderStrong, frame)) {
    Row(Modifier.fillMaxWidth().padding(horizontal = S.s4, vertical = S.s1_5), verticalAlignment = Alignment.CenterVertically) {
      Text(j3.agents.versionWord("group.installed"), color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.padding(end = S.s3).semantics { heading() })
      if (canCheck) {
        Text(
          CHECK_AGAIN, color = Kit.colors.link, style = Kit.type.secondary,
          modifier = Modifier.clickable(role = Role.Button, onClick = actions.checkAgain),
        )
      }
      Box(Modifier.weight(1f))
      Text(j3.agents.SHOW_IN_PICKERS, color = Kit.colors.inkMuted, style = Kit.type.secondary)
    }
    @Composable
    fun Rows(group: List<AgentsPageRow>) {
      for (row in group) androidx.compose.runtime.key(row.id) {
        SettingsDividerLine()
        AgentRow(row, editable, press = { actions.press(row, it) }, flip = { actions.flip(row) }, adapter = { actions.adapter(row, it) })
      }
    }
    Rows(installed)
    if (others.isNotEmpty()) {
      SettingsDividerLine()
      val here = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
      // Its height too, so that the group stands at the top and not its heading at the foot.
      Column(Modifier.bringIntoViewRequester(here)) {
        Text(
          j3.agents.versionWord("group.others"), color = Kit.colors.inkMuted, style = Kit.type.secondary,
          modifier = Modifier.padding(horizontal = S.s4, vertical = S.s1_5).semantics { heading() },
        )
        Rows(others)
      }
      androidx.compose.runtime.LaunchedEffect(toOthers) { if (toOthers) here.bringIntoView() }
    }
  }
  pathSkip?.let { PathSkipLine(it) }
  PageButton("Add agent…", enabled = editable, press = actions.add)
  under()
}

@Composable
private fun VersionSwitch(title: String, note: SourceLine, on: Boolean, editable: Boolean, warning: String? = null, flip: () -> Unit) {
  Row(
    Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(S.s3), verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      Text(title, color = Kit.colors.ink, style = Kit.type.body)
      SourceLineText(note)
      warning?.let { Text(it, Modifier.padding(top = S.s1), color = Kit.colors.warning, style = Kit.type.secondary) }
    }
    PageSwitch(on, title, enabled = editable, flip = flip)
  }
}

/** The line about folders of the PATH that j3 passed over, as board `PathSkip` draws it: dim, 12, with a mark of information. */
@Composable
private fun PathSkipLine(text: String) {
  Row(Modifier.fillMaxWidth().padding(horizontal = S.s3), horizontalArrangement = Arrangement.spacedBy(S.s2)) {
    Text("ⓘ", color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.width(Kit.size.icon.dp).clearAndSetSemantics {})
    Text(text, color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.weight(1f))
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
  private val changed: (String) -> Unit = {},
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
        if (kept) changed(press.row.project)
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

@Composable
private fun TalkRows(rows: List<TalkRow>, pick: (TalkRow, TalkSetting, j3.talk.Level) -> Unit) {
  if (rows.isEmpty()) {
    SectionHeading(settingsPageWord("agents.empty"))
    return
  }
  SectionHeading(settingsPageWord("agents.access.note"))
  for (row in rows) {
    SettingsCard {
      Text(row.name, color = Kit.colors.ink, style = Kit.type.bodyStrong)
      if (rows.count { it.name == row.name } > 1) SectionHeading(row.project)
      SettingsDivider()
      TalkControl(j3.talk.TALK_SETTING, "", row.level, talkWarning(row, TalkSetting.MESSAGE)) { pick(row, TalkSetting.MESSAGE, it) }
      SettingsDivider()
      TalkControl(j3.talk.START_SETTING, j3.talk.START_SETTING_LINE, row.start, talkWarning(row, TalkSetting.START)) {
        pick(row, TalkSetting.START, it)
      }
    }
  }
  Text(j3.talk.TALK_LIMITS_LINE, color = Kit.colors.inkMuted, style = Kit.type.secondary)
}

@Composable
private fun TalkControl(title: String, note: String, chosen: j3.talk.Level, warning: String?, pick: (j3.talk.Level) -> Unit) {
  SettingsRow(title, note) {
    val levels = j3.talk.Level.entries
    AgentChoices(title, levels.map { it.label }, levels.indexOf(chosen), true) { pick(levels[it]) }
  }
  warning?.let { Text(it, color = Kit.colors.warning, style = Kit.type.secondary, modifier = Modifier.padding(top = S.s1)) }
}


/** Leave the description room alongside the controls. Never squeeze the last option out of the group. */
@Composable
private fun AgentChoices(title: String, labels: List<String>, selected: Int, enabled: Boolean, pick: (Int) -> Unit) {
  if (labels.size < 2) {
    Text(labels.firstOrNull().orEmpty(), style = Kit.type.body, color = Kit.colors.ink)
    return
  }
  val measurer = rememberTextMeasurer()
  val style = Kit.type.body
  val density = androidx.compose.ui.platform.LocalDensity.current
  val width = with(density) {
    labels.sumOf { measurer.measure(it, style).size.width + 2 * S.s3.roundToPx() + KitSpace.stroke.roundToPx() }.toDp() + KitSpace.stroke
  }
  BoxWithConstraints {
    val available = if (maxWidth < (Kit.size.controlH * 16).dp) maxWidth else maxWidth - (Kit.size.controlH * 6).dp
    if (labels.size in 2..SEGMENTED_MAX && width <= available && selected >= 0) {
      Segmented(labels, selected, pick, enabled = enabled)
    }
    else {
      val value = labels.getOrNull(selected).orEmpty()
      val requester = remember { FocusRequester() }
      var open by remember(enabled, labels) { mutableStateOf(false) }
      MenuTrigger(value, open, { open = true }, Modifier.widthIn(max = available).focusRequester(requester),
                  enabled = enabled, said = "$title $value")
      if (open) {
        val close = {
          open = false
          requester.requestFocus()
          Unit
        }
        Popup(onDismissRequest = close, properties = PopupProperties(focusable = true)) {
          val items = labels.mapIndexed { index, label -> MenuItem(label) { pick(index) } }
          KitMenu(listOf(items), close, Modifier.verticalScroll(rememberScrollState()))
        }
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
    font = j3.ui.kit.KitSwingType().body.deriveFont(mapOf(java.awt.font.TextAttribute.FAMILY to java.awt.Font.MONOSPACED))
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

  private val adapters get() = j3.agents.AdapterService.getInstance().fetches

  /** The page has states of its own while it holds a program that is not stored. */
  private val look = PageLook({ service.values.value.agentPrograms }, { model.shown.programs }) { programs, before ->
    statesService.forPage(programs, from = before ?: statesService.states)
  }
  private val states: AgentStates get() = look.own ?: AgentsPageDev.states ?: statesService.states

  /** The newest versions for the page's own states: what the app knows is of the stored programs. */
  private val ownVersions = mutableStateOf<AgentVersions?>(null)
  private val versions: AgentVersions get() = ownVersions.value ?: AgentVersionsService.getInstance().versions
  private val model: PageModel<AgentsEdited> = PageModel({ service.values.value.let { AgentsEdited(it.customAgents, it.agentPrograms) } }, { service.isLoaded }) { held ->
    storeEdited(held)
  }
  private val edited = mutableStateOf(model.edited)
  private val warnings = mutableStateOf(0)

  /** The installs that had ended when the page opened, by number. */
  private var endedBefore: Set<Long> = emptySet()
  private val loaded = mutableStateOf(service.isLoaded)
  private var open = false
  private var component: JComponent? = null
  var tab by mutableStateOf(AgentTab.SETUP)

  /** The page was asked for to install an agent: it opens at those that are not there. */
  var toOthers by mutableStateOf(false)

  override fun getId(): String = SettingsPage.AGENTS.id

  override fun getDisplayName(): String = SettingsPage.AGENTS.title

  private fun set(held: AgentsEdited) {
    model.edited = held
    edited.value = model.edited
    lookWith(model.edited.programs)
  }

  /** Writes what the page changed, and leaves a program and an agent that were stored meanwhile as they are. */
  private fun storeEdited(held: AgentsEdited) {
    val opened = model.shown
    service.change {
      it.copy(customAgents = editedCustom(it.customAgents, opened.custom, held.custom), agentPrograms = editedPrograms(it.agentPrograms, opened.programs, held.programs))
    }
  }

  /** The page looks for its agents with [programs], and has newest versions of its own as long as it has states of its own. */
  private fun lookWith(programs: List<AgentProgram>) {
    look.with(programs)
    versionsAsStates()
  }

  private fun versionsAsStates() {
    if (look.own == null) ownVersions.value = null
    else if (ownVersions.value == null) ownVersions.value = AgentVersionsService.getInstance().forPage()
  }

  /** Shows and holds what is stored now, under what the user changed on the page. */
  private fun followStored() {
    val changed = model.rebase { stored, opened, held ->
      AgentsEdited(editedCustom(stored.custom, opened.custom, held.custom), editedPrograms(stored.programs, opened.programs, held.programs))
    }
    if (changed) set(model.edited)
  }

  /** The page shows what the app knows. */
  private fun showStored() {
    look.showStored()
    versionsAsStates()
  }

  private fun form(agent: CustomAgent?) {
    val taken = (AgentDefinitions.all().map { it.id } + model.edited.custom.map { it.id }).toSet()
    val dialog = CustomAgentDialog(component, taken, agent)
    if (dialog.showAndGet()) dialog.agent?.let { set(model.edited.copy(custom = editedAgents(model.edited.custom, it))) }
  }

  /** Takes [path] as the program of the agent [id] (null for the one on `PATH`): a held edit, and the agent is asked again at once with it. */
  private fun locate(id: String, path: String?) {
    set(model.edited.copy(programs = withProgramOf(model.edited.programs, id, path)))
    states.refresh(id)
    // The place of the new program is asked once its check ended.
    lookForVersions(listOf(id))
  }

  private fun lookForVersions(ids: Collection<String>, anew: Boolean = false) = AgentVersionsService.getInstance().lookWhenChecked(states, ids, anew, versions)

  private fun press(row: AgentsPageRow, button: AgentButton) {
    // The entry the row stands for, by the id the row has ([agentsShown]): never an entry for a built-in agent's row.
    val custom = customOf(model.edited.custom, row.id)
    when (button) {
      AgentButton.SIGN_IN, AgentButton.TRY_AGAIN -> SignInTerminal.open(project, component, row.id, row.name)
      AgentButton.REMOVE -> if (custom != null) set(model.edited.copy(custom = model.edited.custom.filterNot { it === custom }))
      AgentButton.INSTALL, AgentButton.UPDATE -> installPage(row.id)?.let { com.intellij.ide.BrowserUtil.browse(it) }
      AgentButton.RUN_UPDATE, AgentButton.CHECK_FOR_UPDATES -> {
        // The program and the version of the row as it was drawn, not what is known by now.
        val offer = row.update ?: return
        // The facts over the terminal say where the version came from.
        val known = versions.newest.value[row.id]?.takeIf { it.program == offer.program.path && (offer.wanted == null || it.version == offer.wanted) && J3SettingsService.getInstance().values.value.agentVersionLook }
        AgentUpdatesService.getInstance().press(
          // What the page changed, over what is stored by now: another window can have changed the rest.
          project, component, offer, look.own?.let { editedPrograms(service.values.value.agentPrograms, model.shown.programs, model.edited.programs) }, known,
        )
      }
      AgentButton.INSTALL_HERE -> openInstall(project, component, row.id)
      AgentButton.OPEN_TERMINAL -> if (row.ofInstall) openInstall(project, component, row.id, last = true) else AgentUpdatesService.getInstance().open(component, row.id)
      AgentButton.HAS_ENDED -> if (row.ofInstall) AgentInstallsService.getInstance().installs.saidEnded(row.id) else AgentUpdatesService.getInstance().saidEnded(row.id)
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
        val state = states.book.all.value[row.id]?.check
        val found = states.book.all.value[row.id]?.cli?.takeIf { !it.located }?.path?.let { shortPath(it, System.getProperty("user.home")) }
        val signIn = row.id.takeIf { state?.signedIn != true && SignInTerminal.offered(it) }
        val dialog = ConfigureAgentDialog(
          component, row.name, programOf(model.edited.programs, row.id), found,
          check = { typed ->
            // Checked with what the field holds now; held only when the dialog is accepted.
            lookWith(withProgramOf(model.edited.programs, row.id, typed))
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
          lookWith(model.edited.programs)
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
      adapters.lookAgain()
      AgentUpdatesService.getInstance().forgetEnded()
      endedBefore = AgentInstallsService.getInstance().runs.value.values.filterNot { it.run.isOpen }.mapTo(HashSet()) { it.number }
      // The places of the agents are asked once their programs are known; the page does not wait for them.
      lookForVersions(j3.agents.AGENT_CATALOG.map { it.id })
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
        adapters.lookAgain()
        lookForVersions(j3.agents.AGENT_CATALOG.map { it.id }, anew = true)
      },
      // Stored at the press, as the fetch of Settings › Git: off asks nobody from now on and forgets what was said.
      flipLook = { on ->
        service.change { it.copy(agentVersionLook = on) }
        if (on) lookForVersions(j3.agents.AGENT_CATALOG.map { it.id })
        else {
          AgentVersionsService.getInstance().versions.forget()
          ownVersions.value?.forget()
        }
      },
      // Stored at the press. It starts nothing: Check for Updates reads it at each press.
      flipJ3Look = { on -> service.change { it.copy(j3VersionLook = on) } },
      // Stored at the press. The threads hear of it at once ([j3.sessions.ThreadSessions]).
      flipSuggest = { on -> service.change { it.copy(suggestNextMessage = on) } },
      flipAntigravity = { on -> service.change { it.copy(steerAntigravity = on) } },
      // Stored at the press. The lock is let go or taken at once ([j3.power.KeepAwakeService]).
      flipAwake = { on -> service.change { it.copy(keepAwake = on) } },
      // Stored at the press. Each message asks for it anew ([j3.talk.TalkLink.reminds]).
      flipRemind = { on -> service.change { it.copy(remindTools = on) } },
      // Stored at the press. A download that runs goes on: it is the user's own to have.
      flipAdapters = { on -> service.change { it.copy(adapterFetch = on) } },
      adapter = { row, link ->
        when (link) {
          AdapterLink.GET_NODE -> com.intellij.ide.BrowserUtil.browse(NODE_PAGE)
          AdapterLink.TRY_AGAIN, AdapterLink.DOWNLOAD -> adapters.press(row.id)
        }
      },
    )
    org.jetbrains.jewel.foundation.enableNewSwingCompositing()
    val home = System.getProperty("user.home")
    return j3.ui.j3ComposePanel {
      val checks by states.checks.collectAsState()
      val ready by states.book.all.collectAsState()
      val signIns by statesService.signIns.collectAsState()
      val refused by AgentUpdatesService.getInstance().refused.collectAsState()
      val holds by j3.agents.AGENT_GATE.holds.collectAsState()
      val updates by AgentUpdatesService.getInstance().updates.collectAsState()
      val installRuns by AgentInstallsService.getInstance().runs.collectAsState()
      val installsNow = installRuns.filterValues { it.number !in endedBefore }.mapValues { it.value.run }
      val newest by versions.newest.collectAsState()
      val adapterStates by adapters.states.collectAsState()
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
      // Another window can store agents and programs while the page is open.
      androidx.compose.runtime.LaunchedEffect(stored.agentPrograms, stored.customAgents) { followStored() }
      val hidden = stored.hiddenAgents.toSet()
      val lookOn = stored.agentVersionLook
      val awakeCannot by j3.power.KeepAwakeService.getInstance().cannot.collectAsState()
      val asking by j3.sessions.ThreadSessions.getInstance().suggesting.asking.collectAsState()
      val shown = revision.let { agentsShown(AgentDefinitions.all().map { AgentShown(it.id, it.name, it.custom?.command) }, held.custom) }
      val rows = pageRows(shown, j3.agents.AGENT_CATALOG) { agent ->
        val entry = j3.agents.AGENT_CATALOG.firstOrNull { it.id == agent.id && agent.command == null }
        if (entry != null) {
          val cli = ready[agent.id]?.cli
          val known = newest[agent.id]?.takeIf { it.isOf(cli) }
          return@pageRows catalogPageRow(
            entry, agent.name, rowCheck(ready[agent.id], checks[agent.id]), cli, hidden, after = signIns[agent.id], update = updates[agent.id], working = working[agent.id] ?: 0, home = home, requests = (holds[agent.id]?.oneOffs ?: 0) > 0,
            offer = offerOf(cli, newest[agent.id], lookOn), newest = known, refused = refused[agent.id],
            installs = j3.agents.canInstallHere(agent.id), install = installsNow[agent.id],
          ).let { row ->
            row.copy(
              source = sourceLine(known, lookOn, now, home).takeIf { updates[agent.id] !is UpdateRun.Running },
              adapter = adapterStates[agent.id]?.let { state -> j3.agents.adapterVersion(agent.id)?.let { adapterLine(it, state) } },
            )
          }
        }
        // An agent of the page that is not set up yet was never asked about: its program is looked for when the page is applied.
        val check = checks[agent.id] ?: AgentCheck.Known(j3.agents.AgentState(true, null, null, "")).takeIf { agent.command != null }
        pageRowOf(agentRow(agent, check, ready[agent.id]?.cli, home, after = signIns[agent.id]), hidden)
      }
      // Read off the UI thread when the page opens, and again after each press, stored in the order of the presses: what the file holds is what is shown.
      val talkScope = androidx.compose.runtime.rememberCoroutineScope()
      val talk = androidx.compose.runtime.remember {
        TalkSettings(
          talkScope,
          projects = { talkProjects(j3.projects.shownThreads(j3.sessions.ThreadSessions.getInstance().store.list())) },
          changed = { j3.sessions.ThreadSessions.getInstance().talk.toolsChanged(it) },
        )
      }
      val talkRows by talk.rows.collectAsState()
      // The agents' PATH is read off the UI thread when the page opens: the login shell's answer may wait.
      val pathSkip = androidx.compose.runtime.produceState<String?>(null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
          j3.agents.pathSkipLine(j3.agents.skippedPathEntries(PathSkipDev.path ?: j3.agents.agentEnv()["PATH"], home), home)
        }
      }.value
      AgentsPageContent(
        rows, warnings.value, actions, editable = loaded.value, measured = { AgentsPageSeen.measured = it },
        talk = talkRows, pathSkip = pathSkip, look = lookOn, adapters = stored.adapterFetch, j3Look = stored.j3VersionLook,
        suggest = stored.suggestNextMessage, stillAsks = asking.values.any { it == AgentDefinitions.claude.id },
        steerAntigravity = stored.steerAntigravity,
        awake = stored.keepAwake, awakeCannot = awakeCannot, remind = stored.remindTools,
        pickTalk = talk::pick, tab = tab, toOthers = toOthers,
      )
    }.also {
      component = it
      AgentsPageSeen.panel = java.lang.ref.WeakReference(it)
    }
  }

  override fun isModified(): Boolean = model.isModified

  override fun apply() {
    val before = service.values.value.agentPrograms
    model.apply()
    // What is stored now can hold more than the page did: another window's changes.
    model.reset()
    edited.value = model.edited
    showStored()
    val now = service.values.value.agentPrograms
    // The agents of the settings are the agents now: each is looked for.
    statesService.programsChanged((before + now).map { it.id }.distinct().filter { programOf(before, it) != programOf(now, it) })
  }

  override fun reset() {
    model.reset()
    edited.value = model.edited
    showStored()
  }

  override fun disposeUIResources() {
    open = false
    component = null
    showStored()
  }
}

/** By agent id, how many of its threads are working: in a turn, or waiting on the user in one. */
internal fun workingByAgent(): Map<String, Int> =
  j3.sessions.ThreadSessions.getInstance().store.list().filter { it.state == j3.threads.ThreadState.WORKING || it.state == j3.threads.ThreadState.WAITING }
    // A thread of an agent the user added that is a catalogue agent counts as that agent's: it runs its program.
    .groupingBy { j3.agents.AgentDefinitions.byId(it.agentId)?.id ?: it.agentId }.eachCount()

/** For dev runs: the states that the page shows in place of the app's, with the fake programs of the run. */
internal object AgentsPageDev {
  @Volatile var states: AgentStates? = null
}

/** For dev runs: the height the agents of the page last said they need, and the panel they are drawn in. */
internal object AgentsPageSeen {
  @Volatile var measured: Int = -1
  @Volatile var panel: java.lang.ref.WeakReference<JComponent>? = null

  /** One line: the height measured, and the panel's height, preferred height and whether it is shown. */
  fun said(): String = panel?.get().let { "measured=$measured panel=${it?.height} preferred=${it?.preferredSize?.height} showing=${it?.isShowing}" }
}
