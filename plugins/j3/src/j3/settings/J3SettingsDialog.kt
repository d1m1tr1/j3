package j3.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.intellij.openapi.application.EDT
import com.intellij.openapi.options.Configurable
import kotlinx.coroutines.launch
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.wm.WindowManager
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import j3.ui.J3Palette
import j3.ui.Shade
import j3.ui.shadeColor
import org.jetbrains.jewel.ui.component.Text
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import java.awt.Point
import javax.swing.JComponent
import javax.swing.JPanel

/** The dialog as the board `Settings` draws it. */
const val SETTINGS_WIDTH: Int = 1080
const val SETTINGS_TOP: Int = 50
const val SETTINGS_BOTTOM: Int = 40
const val SETTINGS_LIST: Int = 240
const val SETTINGS_SEARCH: String = "Search settings"

/** The footer's line, in three parts: the middle one is a file's name, in the monospace font. */
val SETTINGS_FOOT: List<String> = listOf("Project settings live in ", "j3.json", ", checked in. These are yours.")

/** The ground of the list (board: #191A1C), the line beside and under it (#2B2D30), the outline of the search field (#393B40). */
private val LIST_GROUND = Shade(0xF2F3F5, 0x191A1C)
private val SOFT_LINE = Shade(0xDFE1E5, 0x2B2D30)

/**
 * The place of the dialog over a window [frame] wide and high (board: 1080 wide, 50 under the window's top and 40
 * above its bottom, centred; 16 kept at each side of a narrow window): x and y from the window's corner, width, height.
 */
fun settingsBounds(frameWidth: Int, frameHeight: Int): IntArray {
  val width = minOf(SETTINGS_WIDTH, maxOf(frameWidth - 32, 320))
  val height = maxOf(frameHeight - SETTINGS_TOP - SETTINGS_BOTTOM, 240)
  return intArrayOf((frameWidth - width) / 2, SETTINGS_TOP, width, height)
}

/** The section that is shown after the search left [left]: the one that was shown while it is still listed, else the first that is; null when none is left. */
fun sectionShown(shown: SettingsPage, left: List<SettingsPage>): SettingsPage? = if (shown in left) shown else left.firstOrNull()

/**
 * j3's own settings window (board `Settings`): the searchable list of sections, the page of the section that is
 * chosen, and the footer with Cancel, Apply and OK. The pages are [Configurable]s and hold their edits until
 * Apply or OK: Apply stores every changed section and stays, OK stores and closes, Cancel and Esc drop what is held.
 */
internal class J3SettingsDialog(private val project: Project?, private val first: SettingsPage, private val settingId: String? = null) : DialogWrapper(project, true) {
  private val pages: Map<SettingsPage, Configurable> by lazy {
    val made = j3SettingsPages(project ?: com.intellij.openapi.project.ProjectManager.getInstance().defaultProject, ::openFromPage, ::openRulesFromPage)
    SettingsPage.entries.mapNotNull { page -> made.firstOrNull { (it as? com.intellij.openapi.options.SearchableConfigurable)?.id == page.id }?.let { page to it } }.toMap()
  }

  /** The pages that were opened, each with its component: only these can hold an edit. */
  private val opened = LinkedHashMap<SettingsPage, JComponent>()
  private val cards = JPanel(CardLayout())
  private val heading = JBLabel()
  private val beside = JBLabel()
  private val shown = mutableStateOf(first)
  private val query = mutableStateOf("")
  private val dirty = mutableStateOf(false)
  private val problem = mutableStateOf<String?>(null)
  private val notSaved = mutableStateOf<String?>(null)
  private val watch = javax.swing.Timer(300) {
    dirty.value = modified()
    notSaved.value = J3SettingsService.getInstance().takeIf { it.lastSaveFailed }?.let { "Not saved: ${it.lastSaveReason}" }
  }

  init {
    title = "Settings"
    setUndecorated(true)
    init()
    select(sectionShown(first, sections()) ?: first)
    watch.start()
  }

  /** The sections that are there, in the list's order: a platform page that is not there is left out. */
  internal fun sections(): List<SettingsPage> = SettingsPage.entries.filter { it in pages }

  internal fun left(): List<SettingsPage> = sectionsFor(query.value, SETTING_ENTRIES).filter { it in pages }

  internal fun modified(): Boolean = opened.keys.any { pages[it]?.isModified == true }

  internal val shownSection: SettingsPage get() = shown.value

  /** What the head of the page says: the title, and the dim line beside it. */
  internal val head: Pair<String, String> get() = heading.text.orEmpty() to beside.text.orEmpty()

  /** Searches the sections for [text]: the first one left is shown; with none left the page stays as it is. A page keeps what it holds while it is not listed. */
  internal fun search(text: String) {
    query.value = text.take(200)
    sectionShown(shown.value, left())?.let { if (it != shown.value) select(it) }
  }

  /** Shows the section [page]: its page is made when it is first shown, and keeps what it holds while another is shown. */
  internal fun select(page: SettingsPage) {
    val configurable = pages[page] ?: return
    if (page !in opened) {
      val component = configurable.createComponent() ?: return
      configurable.reset()
      opened[page] = component
      cards.add(component, page.name)
    }
    shown.value = page
    (cards.layout as CardLayout).show(cards, page.name)
    heading.text = page.title
    beside.text = sectionLine(page).orEmpty()
    cards.revalidate()
    cards.repaint()
  }

  /** Stores every changed section, once. False when one could not be stored: that section is shown, with why. */
  internal fun applyAll(): Boolean {
    problem.value = null
    for (page in opened.keys.toList()) {
      val configurable = pages[page] ?: continue
      if (!configurable.isModified) continue
      try {
        configurable.apply()
      }
      catch (e: ConfigurationException) {
        select(page)
        problem.value = e.localizedMessage ?: "${page.title} could not be stored."
        return false
      }
    }
    dirty.value = modified()
    return true
  }

  /**
   * `Open j3.json` of the page of the quick actions: the window closes as with Cancel, and the file opens as a tab
   * of the thread it was read for. With edits that were not applied the user is asked first: they would be dropped.
   */
  private fun openFromPage(shown: QuickActionsShown) {
    val known = project ?: return
    val folder = shown.folder ?: return
    val thread = shown.thread ?: return
    if (modified() && com.intellij.openapi.ui.Messages.showYesNoDialog(
        known, "The changes that were not applied are dropped when the settings close.", "Open j3.json", "Close and Open", "Keep Editing", null,
      ) != com.intellij.openapi.ui.Messages.YES) return
    doCancelAction()
    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.EDT).launch {
      if (known.isDisposed) return@launch
      j3.ui.right.openInEditor(known, folder, j3.actions.ProjectActions.FILE_NAME, owner = j3.ui.files.Owner(thread.id, thread.projectPath, thread.workDir))
    }
  }

  /** `Open j3.json` of the page of permissions: the window closes as with Cancel, and the project's own file opens as a tab. */
  private fun openRulesFromPage(projectPath: String) {
    val known = project ?: return
    if (modified() && com.intellij.openapi.ui.Messages.showYesNoDialog(
        known, "The changes that were not applied are dropped when the settings close.", "Open j3.json", "Close and Open", "Keep Editing", null,
      ) != com.intellij.openapi.ui.Messages.YES) return
    doCancelAction()
    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.EDT).launch {
      if (known.isDisposed) return@launch
      j3.ui.right.openInEditor(known, projectPath, j3.actions.ProjectActions.FILE_NAME)
    }
  }

  override fun doOKAction() {
    if (applyAll()) super.doOKAction()
  }

  override fun createActions(): Array<javax.swing.Action> = emptyArray()

  override fun createSouthPanel(): JComponent? = null

  override fun createCenterPanel(): JComponent {
    org.jetbrains.jewel.foundation.enableNewSwingCompositing()
    val list = j3.ui.j3ComposePanel { SettingsList(sections = { left() }, shown = shown, query = query, search = { asked -> search(asked) }) { select(it) } }
    list.preferredSize = Dimension(JBUI.scale(SETTINGS_LIST), 0)
    // The head of a page as the board writes it: the title, and a dim line beside it.
    heading.font = JBUI.Fonts.label(17f).asBold()
    beside.foreground = j3.ui.J3Colors.dim
    val head = JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEFT, JBUI.scale(10), 0)).apply {
      isOpaque = false
      border = JBUI.Borders.emptyBottom(18)
      add(heading)
      add(beside)
    }
    (head.layout as java.awt.FlowLayout).alignOnBaseline = true
    cards.isOpaque = false
    val page = JPanel(BorderLayout()).apply {
      background = j3.ui.J3Colors.panel
      border = JBUI.Borders.empty(16, 24)
      // The first component of the flow stands a gap in: taken back, so the title begins where the page does.
      add(JPanel(BorderLayout()).apply { isOpaque = false; border = JBUI.Borders.emptyLeft(-10); add(head, BorderLayout.CENTER) }, BorderLayout.NORTH)
      add(cards, BorderLayout.CENTER)
    }
    val foot = j3.ui.j3ComposePanel { SettingsFoot(dirty, problem, notSaved, cancel = { doCancelAction() }, apply = { applyAll() }, ok = { doOKAction() }) }
    foot.preferredSize = Dimension(0, JBUI.scale(47))
    return JPanel(BorderLayout()).apply {
      border = com.intellij.ui.RoundedLineBorder(j3.ui.J3Colors.strongLine, JBUI.scale(12), 1)
      add(list, BorderLayout.WEST)
      add(page, BorderLayout.CENTER)
      add(foot, BorderLayout.SOUTH)
      val frame = WindowManager.getInstance().getFrame(project)
      val bounds = settingsBounds(frame?.width ?: 1440, frame?.height ?: 900)
      preferredSize = Dimension(bounds[2], bounds[3])
    }
  }

  override fun createContentPaneBorder(): javax.swing.border.Border? = null

  override fun getInitialLocation(): Point? {
    val frame = WindowManager.getInstance().getFrame(project) ?: return null
    val bounds = settingsBounds(frame.width, frame.height)
    return Point(frame.x + bounds[0], frame.y + bounds[1])
  }

  override fun getPreferredFocusedComponent(): JComponent? = opened[shown.value]

  /** Puts the keyboard on the control of the setting [settingId] of the section that is shown, when its page has one. */
  internal fun focusSetting(): Boolean {
    val id = settingId ?: return false
    val entry = SETTING_ENTRIES.firstOrNull { it.id == id && it.page == shown.value } ?: return false
    val control = controlOf(opened[shown.value] ?: return false, entry.label ?: return false) ?: return false
    control.scrollRectToVisible(java.awt.Rectangle(0, 0, control.width, control.height))
    return control.requestFocusInWindow()
  }

  override fun show() {
    javax.swing.SwingUtilities.invokeLater { focusSetting() }
    super.show()
  }

  override fun dispose() {
    watch.stop()
    for (page in opened.keys) pages[page]?.disposeUIResources()
    super.dispose()
  }
}

/** The control a page has for the setting called [label]: the box of that name, or what the row of that name holds. Null when the page has none. */
internal fun controlOf(page: JComponent, label: String): JComponent? {
  val all = com.intellij.util.ui.UIUtil.uiTraverser(page).filter(JComponent::class.java).toList()
  all.firstOrNull { it is javax.swing.AbstractButton && it.text == label }?.let { return it }
  val named = all.firstOrNull { it is javax.swing.JLabel && it.text?.trim()?.removeSuffix(":").equals(label, ignoreCase = true) } as? javax.swing.JLabel
  return named?.labelFor as? JComponent
}

/** The list of sections with its search field, as the board draws it. */
@Composable
private fun SettingsList(sections: () -> List<SettingsPage>, shown: MutableState<SettingsPage>, query: MutableState<String>, search: (String) -> Unit, pick: (SettingsPage) -> Unit) {
  // Read here, so that the list is drawn again when the search changes.
  val asked = query.value
  val left = sections()
  val dim = shadeColor(J3Palette.dim)
  val text = shadeColor(J3Palette.text)
  Row(Modifier.fillMaxSize()) {
    Column(Modifier.weight(1f).fillMaxSize().background(shadeColor(LIST_GROUND)).padding(horizontal = 8.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
      Row(
        Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp).fillMaxWidth().border(1.dp, shadeColor(J3Palette.line), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
      ) {
        org.jetbrains.jewel.ui.component.Icon(org.jetbrains.jewel.ui.icons.AllIconsKeys.Actions.Search, null, Modifier.size(14.dp), tint = dim)
        Box(Modifier.weight(1f)) {
          if (asked.isEmpty()) Text(SETTINGS_SEARCH, color = dim, maxLines = 1, softWrap = false)
          BasicTextField(
            asked, search, singleLine = true, textStyle = TextStyle(color = text, fontSize = 13.sp), cursorBrush = SolidColor(text),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = SETTINGS_SEARCH },
          )
        }
      }
      if (left.isEmpty()) Text(SETTINGS_NO_MATCH, color = dim, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
      Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(1.dp)) {
        for (page in left) {
          val on = page == shown.value
          Text(
            page.title, color = if (on) Color.White else text, maxLines = 1, softWrap = false,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(if (on) shadeColor(J3Palette.selection) else Color.Transparent)
              .clickable(role = Role.Tab) { pick(page) }.semantics { selected = on }.padding(horizontal = 10.dp, vertical = 5.dp),
          )
        }
      }
    }
    Box(Modifier.size(1.dp, 10_000.dp).background(shadeColor(SOFT_LINE)))
  }
}

/** A button of the footer as the board draws it: a thin outline with corners of 6, or the accent for OK. */
@Composable
private fun FootButton(words: String, accent: Boolean = false, enabled: Boolean = true, press: () -> Unit) {
  val shape = RoundedCornerShape(6.dp)
  val ground = if (accent) Modifier.background(shadeColor(J3Palette.accent), shape).border(1.dp, shadeColor(J3Palette.accent), shape) else Modifier.border(1.dp, shadeColor(J3Palette.strongLine), shape)
  val colour = when {
    !enabled -> shadeColor(J3Palette.disabledText)
    accent -> shadeColor(J3Palette.onAccent)
    else -> shadeColor(J3Palette.text)
  }
  Text(
    words, color = colour, fontWeight = if (accent) FontWeight.Medium else FontWeight.Normal, maxLines = 1, softWrap = false,
    modifier = Modifier.clip(shape).then(ground).clickable(enabled = enabled, role = Role.Button, onClick = press).padding(horizontal = 14.dp, vertical = 4.dp),
  )
}

/** The footer: whose settings these are, then Cancel, Apply and OK. Apply is off while nothing is changed. */
@Composable
private fun SettingsFoot(dirty: MutableState<Boolean>, problem: MutableState<String?>, notSaved: MutableState<String?>, cancel: () -> Unit, apply: () -> Unit, ok: () -> Unit) {
  val dim = shadeColor(J3Palette.dim)
  Column(Modifier.fillMaxSize().background(shadeColor(J3Palette.panel))) {
    Box(Modifier.fillMaxWidth().size(10_000.dp, 1.dp).background(shadeColor(SOFT_LINE)))
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      val said = problem.value ?: notSaved.value
      if (said != null) Text(said, color = shadeColor(J3Palette.red), fontSize = 12.sp, maxLines = 1, modifier = Modifier.weight(1f))
      else Row(Modifier.weight(1f)) {
        Text(SETTINGS_FOOT[0], color = dim, fontSize = 12.sp, maxLines = 1, softWrap = false)
        Text(SETTINGS_FOOT[1], color = dim, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
        Text(SETTINGS_FOOT[2], color = dim, fontSize = 12.sp, maxLines = 1, softWrap = false)
      }
      FootButton("Cancel", press = cancel)
      FootButton("Apply", enabled = dirty.value, press = apply)
      FootButton("OK", accent = true, press = ok)
    }
  }
}
