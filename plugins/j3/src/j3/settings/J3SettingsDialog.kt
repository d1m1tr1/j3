package j3.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import com.intellij.openapi.application.EDT
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.wm.WindowManager
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import j3.ui.ThreadListIcons
import j3.ui.kit.ButtonKind
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitColor
import j3.ui.kit.KitField
import j3.ui.kit.KitList
import j3.ui.kit.KitListState
import j3.ui.kit.KitRadius
import j3.ui.kit.KitRow
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwing.space as px
import j3.ui.kit.KitSwingType
import j3.ui.kit.settingsCard
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import java.awt.Point
import javax.swing.JComponent
import javax.swing.JPanel
import kotlinx.coroutines.launch

/** The dialog as the board `Settings` draws it. */
const val SETTINGS_WIDTH: Int = 1080
const val SETTINGS_TOP: Int = 50
const val SETTINGS_BOTTOM: Int = 40
const val SETTINGS_LIST: Int = 240
const val SETTINGS_SEARCH: String = "Search settings"

/** The footer's line, in three parts: the middle one is a file's name, in the monospace font. */
val SETTINGS_FOOT: List<String> = listOf("Project settings live in ", "j3.json", ", checked in. These are yours.")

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
    if (shown.value == SettingsPage.AGENTS && settingId != null) {
      (pages[SettingsPage.AGENTS] as? J3AgentsSection)?.let {
        it.select(agentTabFor(settingId))
        if (settingId == AGENTS_TO_INSTALL) it.showOthers()
      }
    }
    watch.start()
    open = this
  }

  companion object {
    /** The settings window that is open; the user can open one at a time. On the UI thread. */
    private var open: J3SettingsDialog? = null

    /** Stores what the user changed in the open settings and did not apply. False when it could not be stored: the settings say why. */
    fun storeOpen(): Boolean = open?.applyAll() ?: true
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
    val page = sectionShown(shown.value, left()) ?: return
    if (page != shown.value) select(page)
    else if (page == SettingsPage.AGENTS) showAgentMatch()
  }

  private fun showAgentMatch() {
    val tab = agentSearchTab(query.value) ?: return
    (pages[SettingsPage.AGENTS] as? J3AgentsSection)?.select(tab)
  }

  /** Shows the section [page]: its page is made when it is first shown, and keeps what it holds while another is shown. */
  internal fun select(page: SettingsPage) {
    val configurable = pages[page] ?: return
    if (page !in opened) {
      val component = configurable.createComponent() ?: return
      configurable.reset()
      opened[page] = component
      val view = when (page) {
        SettingsPage.WORKTREES, SettingsPage.NOTIFICATIONS -> {
          val column = JPanel(BorderLayout()).apply {
            isOpaque = false
            add(settingsCard(component), BorderLayout.NORTH)
          }
          com.intellij.ui.components.JBScrollPane(column).apply {
            border = JBUI.Borders.empty()
            isOpaque = false
            viewport.isOpaque = false
          }
        }
        else -> component
      }
      cards.add(view, page.name)
    }
    if (page == SettingsPage.AGENTS) showAgentMatch()
    shown.value = page
    (cards.layout as CardLayout).show(cards, page.name)
    heading.text = page.title
    beside.text = sectionLine(page).orEmpty()
    beside.toolTipText = beside.text.ifEmpty { null }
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
        if (page !in left()) query.value = ""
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
    val frame = WindowManager.getInstance().getFrame(project)
    val bounds = settingsBounds(frame?.width ?: 1440, frame?.height ?: 900)
    list.preferredSize = Dimension(minOf(px(SETTINGS_LIST), bounds[2] / 3), 0)
    val type = KitSwingType()
    heading.font = type.title
    heading.foreground = KitSwing.color(KitColor.Ink)
    beside.font = type.secondary
    beside.foreground = KitSwing.color(KitColor.InkMuted)
    val head = JPanel(BorderLayout(px(KitSpace.s3), 0)).apply {
      isOpaque = false
      border = JBUI.Borders.emptyBottom(KitSpace.s4)
      add(heading, BorderLayout.WEST)
      add(beside, BorderLayout.CENTER)
    }
    cards.isOpaque = false
    val page = JPanel(BorderLayout()).apply {
      background = KitSwing.color(KitColor.SurfaceIsland)
      border = JBUI.Borders.empty(KitSpace.s4, KitSpace.s6)
      add(head, BorderLayout.NORTH)
      add(cards, BorderLayout.CENTER)
    }
    val foot = j3.ui.j3ComposePanel { SettingsFoot(dirty, problem, notSaved, cancel = { doCancelAction() }, apply = { applyAll() }, ok = { doOKAction() }) }
    foot.preferredSize = Dimension(0, px(type.sizes.controlH + KitSpace.s2 * 2 + 1))
    return JPanel(BorderLayout()).apply {
      border = com.intellij.ui.RoundedLineBorder(KitSwing.color(KitColor.Border), px(KitRadius.popup * 2), px(1))
      add(list, BorderLayout.WEST)
      add(page, BorderLayout.CENTER)
      add(foot, BorderLayout.SOUTH)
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
    if (entry.label == MOTION_SETTING) return (pages[SettingsPage.APPEARANCE] as? J3AppearanceConfigurable)?.focusMotion() ?: false
    val control = controlOf(opened[shown.value] ?: return false, entry.label ?: return false) ?: return false
    control.scrollRectToVisible(java.awt.Rectangle(0, 0, control.width, control.height))
    return control.requestFocusInWindow()
  }

  override fun show() {
    javax.swing.SwingUtilities.invokeLater { focusSetting() }
    super.show()
  }

  override fun dispose() {
    if (open === this) open = null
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
internal fun SettingsList(
  sections: () -> List<SettingsPage>, shown: MutableState<SettingsPage>, query: MutableState<String>,
  search: (String) -> Unit, pick: (SettingsPage) -> Unit,
) {
  val left = sections()
  val state = remember { KitListState() }
  Row(Modifier.fillMaxSize()) {
    Column(
      Modifier.weight(1f).fillMaxHeight().background(Kit.colors.surfaceSunken).padding(horizontal = KitSpace.dp.s2, vertical = KitSpace.dp.s3),
      verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s2),
    ) {
      KitField(query.value, search, Modifier.fillMaxWidth(), placeholder = SETTINGS_SEARCH, icon = ThreadListIcons.search)
      if (left.isEmpty()) {
        BasicText(SETTINGS_NO_MATCH, Modifier.padding(KitSpace.dp.s2), style = Kit.type.body.copy(color = Kit.colors.inkMuted))
      }
      KitList(
        left.size, state, Modifier.weight(1f), label = { left[it].title }, key = { left[it].name },
        gap = KitSpace.s1, onOpen = { pick(left[it]) },
      ) { index, inList ->
        val page = left[index]
        KitRow(AnnotatedString(page.title), selected = page == shown.value, inList = inList, onClick = { pick(page) })
      }
    }
    Box(Modifier.fillMaxHeight().width(KitSpace.stroke).background(Kit.colors.border))
  }
}

@Composable
internal fun SettingsFoot(
  dirty: MutableState<Boolean>, problem: MutableState<String?>, notSaved: MutableState<String?>,
  cancel: () -> Unit, apply: () -> Unit, ok: () -> Unit,
) {
  Column(Modifier.fillMaxSize().background(Kit.colors.surfaceIsland)) {
    Box(Modifier.fillMaxWidth().height(KitSpace.stroke).background(Kit.colors.border))
    Row(
      Modifier.fillMaxSize().padding(horizontal = KitSpace.dp.s4),
      horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically,
    ) {
      val error = problem.value ?: notSaved.value
      val message = error?.let { AnnotatedString(it) } ?: buildAnnotatedString {
        append(SETTINGS_FOOT[0])
        withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(SETTINGS_FOOT[1]) }
        append(SETTINGS_FOOT[2])
      }
      BasicText(
        message, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
        style = Kit.type.secondary.copy(color = if (error == null) Kit.colors.inkMuted else Kit.colors.danger),
      )
      KitButton("Cancel", cancel)
      KitButton("Apply", apply, enabled = dirty.value)
      KitButton("OK", ok, kind = ButtonKind.Primary)
    }
  }
}
