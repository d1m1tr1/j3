package j3.ui.right

import com.intellij.diff.FrameDiffTool
import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.ui.CollectionListModel
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.ui.render.RenderingUtil
import com.intellij.util.ui.JBUI
import j3.changes.ChangeKind
import j3.form
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSizes
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import j3.ui.panel.ThreadPanelState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.FlowLayout
import java.nio.file.Path
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel

/**
 * Set in the context of a diff panel of the right side. [J3DiffExtension] hands each viewer made in such a panel
 * to the function kept under it.
 */
internal val J3_RIGHT_PANEL: Key<(FrameDiffTool.DiffViewer) -> Unit> = Key.create("j3.right.panel")

/** What the Changes tab asks of the window around it. */
internal class ChangesTabActions(
  /** Brings up the platform's own commit window, where single files and lines can be chosen. */
  val openCommitWindow: () -> Unit = {}, val refresh: () -> Unit = {},
  /** Brings up the Git log. */
  val gitLog: () -> Unit = {},
  /** Commits the files of the selection for the thread, with what is typed and ticked for it. */
  /** With [andPush] a push of the thread's branch is asked for after a commit that was made: j3 shows what goes where and asks first. */
  /** [root] names the one repository the commit is made in, for a thread whose folder holds several; null for the folder of the thread. */
  val commit: (threadId: String, selection: j3.git.CommitSelection, andPush: Boolean, root: String?) -> Unit = { _, _, _, _ -> },
  val stopCommit: (threadId: String) -> Unit = {},
  /** The user typed a commit message for the thread, or ticked or unticked Amend. */
  /** [root] is the repository that the commit area names: null for the folder of the thread. */
  val draftCommit: (threadId: String, draft: CommitDraft, root: String?) -> Unit = { _, _, _ -> },
  /** Reads what a merge of the thread's branch into its base would meet, and asks the user. Merges nothing before the answer. */
  val askMerge: (threadId: String, base: String) -> Unit = { _, _ -> },
  val stopMerge: (threadId: String) -> Unit = {},
  /** Settles the thread, with the question about its folder that settling has. */
  val settle: (threadId: String) -> Unit = {},
  /** Works out what a push of the thread would do and shows it. Pushes nothing. */
  val askPush: (threadId: String, root: String?) -> Unit = { _, _ -> },
  /** Runs the push that is shown for the thread. */
  /** [shown] is the push that the window showed at the press. */
  val confirmPush: (threadId: String, shown: j3.git.PushState.Asking) -> Unit = { _, _ -> },
  val dismissPush: (threadId: String) -> Unit = {},
  /** Opens a web address in the browser. */
  val browse: (String) -> Unit = {},
  /** Brings the diff tab of a thread to the front. It shows the file that is chosen for the thread. */
  val openDiff: (threadId: String) -> Unit = {},
  /** Asks the thread's agent once for a message for the files of the selection, in the repository [root] names (null: the thread's folder). */
  val generate: (threadId: String, selection: j3.git.CommitSelection, root: String?) -> Unit = { _, _, _ -> },
  /** Puts the generated message that is offered into the box. */
  val useGenerated: (threadId: String) -> Unit = {},
  /** The Review button for a thread with [files] in the scope said in [scopeWords]. */
  val reviewButton: (threadId: String, files: Int, scopeWords: String, scope: ChangeScope) -> j3.review.ReviewButton = { _, _, _, _ -> j3.review.ReviewButton(false, j3.review.REVIEW_NOTHING) },
  /** A press of Review: opens the review that is open, else starts one. */
  val review: (threadId: String, scope: ChangeScope, base: String?, files: Int, scopeWords: String) -> Unit = { _, _, _, _, _ -> },
  /** Puts a generated message into the box when the box is still as it was at the press. */
  val fillGenerated: (threadId: String, root: String?, paths: List<String>) -> Unit = { _, _, _ -> },
  /** Drops the generated message that is offered, or the reason none came. */
  val dismissGenerated: (threadId: String) -> Unit = {},
  /** Marks a file of a thread as viewed, or takes the mark back. */
  val setViewed: (threadId: String, path: String, viewed: Boolean) -> Unit = { _, _, _ -> },
  /** `Push & create PR…` of the Pull request block: the sheet of [threadId] with the files the list shows ([selection]). */
  val ship: (threadId: String, selection: j3.git.CommitSelection) -> Unit = { _, _ -> },
  /** The list shows these files for [threadId] now: what `Commit & PR` of the thread bar commits. */
  val selectionShown: (threadId: String, selection: j3.git.CommitSelection) -> Unit = { _, _ -> },
)

/** The line under the commit area about a thread's push, and the buttons that go with it: label to what it does. */
internal class PushLine(val text: String, val problem: Boolean = false, val confirm: Boolean = false, val dismiss: String? = null, val link: String? = null)

/** What the Changes tab says about a push in [state]. Null when there is nothing to say. */
internal fun pushLine(state: j3.git.PushState): PushLine? {
  fun place(target: j3.git.PushTarget) = "the branch ${target.branch} to ${target.remote} (${target.url})"
  return when (state) {
    j3.git.PushState.Idle -> null
    is j3.git.PushState.Asking -> PushLine("Push ${place(state.target)}? Nothing is forced.", confirm = true, dismiss = "Cancel")
    is j3.git.PushState.Running -> PushLine("Pushing ${place(state.target)}…")
    is j3.git.PushState.Pushed -> PushLine("Pushed ${place(state.target)}." + (state.warning?.let { " $it" } ?: ""), problem = state.warning != null, dismiss = "Close", link = state.link)
    is j3.git.PushState.Failed -> PushLine("Not pushed. ${state.reason}", problem = true, dismiss = "Close")
  }
}

/** Text that wraps and is never read as markup: file names come from the repository. */
internal fun plainText(): JBTextArea = JBTextArea().apply {
  isEditable = false
  isOpaque = false
  lineWrap = true
  wrapStyleWord = true
  border = JBUI.Borders.empty()
  font = KitSwingType().body
  foreground = KitSwing.color(KitColor.Ink)
  isFocusable = false
}

private val HOVERED_ROW = com.intellij.openapi.util.Key.create<Int>("j3.changes.hoveredRow")

/**
 * What the list of Changes needs so that its rows draw their own grounds. It sets the background of the plain row.
 * It also turns off the hover ground of the platform. The row paints the only hover ground, so the contrast test checks what is painted.
 */
internal fun styleChangeList(list: JList<*>) {
  list.background = KitSwing.color(KitColor.SurfaceIsland)
  // The row draws its own selection ground, rounded. The platform fills a square one first, from this property, focused or not: make it the plain ground.
  list.selectionBackground = list.background
  val plain = list.background
  com.intellij.ui.ClientProperty.put(list, RenderingUtil.CUSTOM_SELECTION_BACKGROUND, java.util.function.Supplier { plain })
  RenderingUtil.setHoverPaintingDisabled(list, true)
}

/** The row under [point], or -1 when the point is in the empty space under the last row. */
internal fun changeHoverIndex(list: JList<*>, point: java.awt.Point): Int =
  list.locationToIndex(point).takeIf { it >= 0 && list.getCellBounds(it, it)?.contains(point) == true } ?: -1

/**
 * The row under the pointer after the list moved, or -1. [mouse] is the pointer in the list, and null when it is
 * outside. [hit] gives the row at a point, or -1.
 */
internal fun changeHoverAfterMove(mouse: java.awt.Point?, hit: (java.awt.Point) -> Int): Int = mouse?.let(hit) ?: -1

/** The row the pointer is on, or -1. */
internal fun changeHovered(list: JList<*>): Int = (list as JComponent).getClientProperty(HOVERED_ROW) as? Int ?: -1

private fun installChangeHover(list: JList<*>) {
  fun set(index: Int) {
    val old = changeHovered(list)
    if (old == index) return
    list.putClientProperty(HOVERED_ROW, index)
    for (row in listOf(old, index)) list.getCellBounds(row, row)?.let { list.repaint(0, it.y, list.width, it.height) }
  }
  list.addMouseMotionListener(object : java.awt.event.MouseMotionAdapter() {
    override fun mouseMoved(e: java.awt.event.MouseEvent) = set(changeHoverIndex(list, e.point))
  })
  // A scroll moves the list under a pointer that stands still: the row under it is found again.
  list.addComponentListener(object : java.awt.event.ComponentAdapter() {
    override fun componentMoved(e: java.awt.event.ComponentEvent) = set(changeHoverAfterMove(list.mousePosition) { changeHoverIndex(list, it) })
  })
  list.addMouseListener(object : java.awt.event.MouseAdapter() {
    override fun mouseExited(e: java.awt.event.MouseEvent) = set(-1)
  })
}

/**
 * The words of a file row, drawn as one line. First the name in the text colour. Then the folder, in the secondary style,
 * cut from its left side with `…` to the room that is left ([cutFolder]). The name is cut at its end when it alone
 * is too long. The preferred width is small, so the row takes the width of the list. Right-to-left layout is out of scope.
 */
internal class ChangeFileText : javax.swing.JComponent() {
  var fileName = ""
  var folder = ""
  var nameInk: java.awt.Color = KitSwing.color(KitColor.Ink)
  var folderInk: java.awt.Color = KitSwing.color(KitColor.InkMuted)

  private val type = KitSwingType()
  private val folderFont = type.secondary

  override fun getPreferredSize(): java.awt.Dimension {
    return java.awt.Dimension(JBUI.scale(MIN_WIDTH), getFontMetrics(type.body).height)
  }

  override fun getMinimumSize(): java.awt.Dimension = java.awt.Dimension(0, preferredSize.height)

  override fun paintComponent(g: java.awt.Graphics) {
    val g2 = g.create() as java.awt.Graphics2D
    try {
      com.intellij.util.ui.GraphicsUtil.setupAAPainting(g2)
      val nameMetrics = g2.getFontMetrics(type.body)
      val folderMetrics = g2.getFontMetrics(folderFont)
      val base = (height - nameMetrics.height) / 2 + nameMetrics.ascent
      val shown = cutEnd(fileName) { nameMetrics.stringWidth(it) <= width }
      g2.font = type.body
      g2.color = nameInk
      g2.drawString(shown, 0, base)
      val room = width - nameMetrics.stringWidth(shown) - GAP
      if (folder.isNotEmpty() && shown == fileName && room > folderMetrics.stringWidth("…")) {
        g2.font = folderFont
        g2.color = folderInk
        g2.drawString(cutFolder(folder) { folderMetrics.stringWidth(it) <= room }, nameMetrics.stringWidth(shown) + GAP, base)
      }
    }
    finally {
      g2.dispose()
    }
  }

  private companion object {
    val GAP get() = KitSwing.space(KitSpace.s2)
    const val MIN_WIDTH = 60
  }
}

/**
 * One row of the list. A group: a chevron, a folder, the folder's name and the number of its files. A file: its
 * status letter, its name, its folder (dim) and its counts, with a tick when it is viewed. The row under the
 * pointer has a hover ground, and the row that is picked has a rounded ground. [grouped] says whether the list has groups.
 */
internal class ChangeRowView(private val grouped: () -> Boolean) : JPanel(BorderLayout(KitSwing.space(KitSpace.s2), 0)), ListCellRenderer<ChangeRow> {
  private val chevron = JBLabel()
  private val letter = JBLabel().apply {
    horizontalAlignment = javax.swing.SwingConstants.CENTER
    font = KitSwingType().secondary
    preferredSize = java.awt.Dimension(maxOf(KitSwing.space(j3.ui.kit.CHANGE_KIND_W), getFontMetrics(font).stringWidth("M")), preferredSize.height)
  }
  private val name = SimpleColoredComponent().apply { isOpaque = false; iconTextGap = KitSwing.space(KitSpace.s1_5); ipad = JBUI.emptyInsets(); myBorder = null }
  private val fileText = ChangeFileText()
  private val tag = SimpleColoredComponent().apply {
    isOpaque = false
    ipad = JBUI.emptyInsets()
    myBorder = null
    font = java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, KitSwingType().secondary.size)
  }

  /** The text and colours of the rendered counts, including a renderer reused after selection. */
  @org.jetbrains.annotations.TestOnly
  internal fun countInks(): Map<String, Int> = buildMap {
    val fragments = tag.iterator()
    while (fragments.hasNext()) {
      val text = fragments.next()
      fragments.textAttributes.fgColor?.let { put(text, it.rgb) }
    }
  }

  private var ground = RowGround.PLAIN
  private var active = false
  private var spoken = ""
  private var letterTip: String? = null

  init {
    isOpaque = false
    add(chevron, BorderLayout.WEST)
    add(name, BorderLayout.CENTER)
    add(tag, BorderLayout.EAST)
  }

  /** The west and the centre of the row: a file has its letter and its words, the other rows a chevron and a name. Only these are children. */
  private fun showFile(file: Boolean) {
    removeAll()
    add(if (file) letter else chevron, BorderLayout.WEST)
    add(if (file) fileText else name, BorderLayout.CENTER)
    add(tag, BorderLayout.EAST)
  }

  override fun getListCellRendererComponent(list: JList<out ChangeRow>, value: ChangeRow, index: Int, selected: Boolean, focused: Boolean): Component {
    active = focused || list.hasFocus()
    ground = when {
      selected -> RowGround.SELECTED
      changeHovered(list) == index -> RowGround.HOVER
      else -> RowGround.PLAIN
    }
    val small = SimpleTextAttributes.STYLE_SMALLER
    val dimInk = KitSwing.color(dimInk(ground))
    val addedInk = KitSwing.color(countInk(ground, added = true))
    val removedInk = KitSwing.color(countInk(ground, added = false))
    val dim = SimpleTextAttributes(small, dimInk)
    name.clear()
    tag.clear()
    letterTip = null
    spoken = ""
    showFile(value is ChangeRow.File)
    when (value) {
      is ChangeRow.Folder -> {
        border = JBUI.Borders.empty(KitSpace.s0_5, KitSpace.s1_5)
        chevron.icon = if (value.open) AllIcons.General.ArrowDown else AllIcons.General.ArrowRight
        chevron.isVisible = true
        name.icon = j3.ui.windows.J3Icons.of(folderTone(value.label))
        name.append(value.label, SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, KitSwing.color(KitColor.Ink)))
        name.append("  ${value.count}", dim)
        spoken = "${value.label}, ${value.count}, ${if (value.open) "open" else "closed"}"
      }
      is ChangeRow.Repo -> {
        // The head of a repository: its name, its branch and its count, and a line in place of files.
        border = JBUI.Borders.empty(KitSpace.s1_5, KitSpace.s1_5, KitSpace.s0_5, KitSpace.s1_5)
        chevron.icon = if (value.open) AllIcons.General.ArrowDown else AllIcons.General.ArrowRight
        chevron.isVisible = true
        name.icon = null
        name.append(value.label, SimpleTextAttributes(SimpleTextAttributes.STYLE_BOLD, KitSwing.color(KitColor.Ink)))
        value.note?.let { name.append("  $it", dim) }
        spoken = "${value.label}${value.note?.let { ", $it" }.orEmpty()}"
      }
      is ChangeRow.Pointer -> {
        border = JBUI.Borders.empty(KitSpace.s0_5, TOP_INDENT, KitSpace.s0_5, KitSpace.s1_5)
        chevron.isVisible = false
        name.icon = if (value.ticked) AllIcons.Diff.GutterCheckBoxSelected else AllIcons.Diff.GutterCheckBox
        name.append(value.text, SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, KitSwing.color(KitColor.Ink)))
        name.append("  ${value.path}", dim)
        spoken = "${value.text}, ${value.path}, ${if (value.ticked) "taken" else "not taken"}"
      }
      is ChangeRow.File -> {
        // In a list of groups a file stands under the name of its group, as drawn. A flat list starts at the letter.
        val indent = when {
          !grouped() -> KitSpace.s2
          value.folder.isEmpty() && '/' in value.name -> FILE_INDENT
          else -> TOP_INDENT
        }
        border = JBUI.Borders.empty(KitSpace.s0_5, indent, KitSpace.s0_5, KitSpace.s1_5)
        val word = statusWord(value.change.kind, value.change.untracked)
        letter.text = statusLetter(value.change.kind)
        letter.foreground = when (value.change.kind) {
          ChangeKind.ADDED -> addedInk
          ChangeKind.DELETED -> removedInk
          ChangeKind.MODIFIED, ChangeKind.RENAMED -> dimInk
        }
        letter.accessibleContext.accessibleName = word
        letterTip = word
        fileText.fileName = value.name
        fileText.folder = value.folder
        fileText.nameInk = KitSwing.color(KitColor.Ink)
        fileText.folderInk = dimInk
        if (value.viewed) tag.append("✓  ", SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, addedInk))
        val (added, removed) = changeCounts(value.change)
        added?.let { tag.append(it, SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, addedInk)) }
        if (added != null && removed != null) tag.append(" ", dim)
        removed?.let { tag.append(it, SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, removedInk)) }
        changeWord(value.change)?.let { tag.append(it, dim) }
        spoken = listOfNotNull(word, value.name, value.change.path.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }, added, removed, changeWord(value.change), if (value.viewed) "viewed" else null).joinToString(", ")
      }
    }
    return this
  }

  private val rowHeight = KitSwing.space(KitSwingType().sizes.row1)

  override fun getPreferredSize() = super.getPreferredSize().apply { height = maxOf(height, rowHeight) }

  /** The status word, over the letter of a file row. */
  override fun getToolTipText(event: java.awt.event.MouseEvent): String? {
    val left = insets.left
    return letterTip?.takeIf { event.x >= left && event.x < left + letter.preferredSize.width }
  }

  override fun getAccessibleContext(): javax.accessibility.AccessibleContext {
    if (accessibleContext == null) accessibleContext = object : AccessibleJPanel() {
      override fun getAccessibleName(): String = spoken
    }
    return accessibleContext
  }

  override fun paintComponent(g: java.awt.Graphics) {
    if (ground != RowGround.PLAIN) {
      val g2 = g.create() as java.awt.Graphics2D
      try {
        g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = KitSwing.color(rowGround(ground, active))
        val arc = KitSwing.space(KitRadius.control) * 2
        g2.fillRoundRect(0, 0, width, height, arc, arc)
      }
      finally {
        g2.dispose()
      }
    }
    super.paintComponent(g)
  }

  private companion object {
    const val TOP_INDENT = KitSizes.ICON + KitSpace.s1_5
    const val FILE_INDENT = TOP_INDENT + KitSizes.ICON + KitSpace.s0_5
  }
}

/** The bar of the viewed files: 4 px high, [share] of it filled. */
private class ViewedBar : javax.swing.JComponent() {
  var share = 0f

  override fun getPreferredSize() = java.awt.Dimension(0, KitSwing.space(j3.ui.kit.METER_H))

  override fun paintComponent(g: java.awt.Graphics) {
    val g2 = g.create() as java.awt.Graphics2D
    try {
      g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
      val arc = height
      g2.color = KitSwing.color(KitColor.SurfaceControl)
      g2.fillRoundRect(0, 0, width, height, arc, arc)
      val filled = (width * share).toInt().coerceAtLeast(if (share > 0f) height else 0)
      g2.color = KitSwing.color(KitColor.Success)
      if (filled > 0) g2.fillRoundRect(0, 0, filled, height, arc, arc)
    }
    finally {
      g2.dispose()
    }
  }
}

/** `Review` as the header draws it: its words, whether it can be pressed, and its tooltip. */
data class ReviewShown(val words: String, val enabled: Boolean, val tooltip: String)

/**
 * The Changes window: the files the thread in front changed, as board 2 draws them. A click or Enter on a file
 * opens its diff in the diff tab of the thread; the arrow keys only pick a row. It follows [threadState]; what was
 * picked per thread is kept in [choices]. Made and used on the UI thread; the disk is read and written off it.
 * What it makes ends when it is disposed.
 */
internal class ChangesTab(
  private val project: Project,
  private val threadState: StateFlow<ThreadPanelState?>,
  private val choices: RightPanelController,
  refreshing: StateFlow<Boolean>,
  private val actions: ChangesTabActions,
  private val pushes: StateFlow<Map<String, j3.git.PushState>> = MutableStateFlow(emptyMap()),
  private val commits: StateFlow<Map<String, j3.git.CommitState>> = MutableStateFlow(emptyMap()),
  private val amends: StateFlow<Map<String, AmendView>> = MutableStateFlow(emptyMap()),
  private val merges: StateFlow<Map<String, j3.git.MergeState>> = MutableStateFlow(emptyMap()),
  /** What `Generate` of each thread shows. */
  private val generates: StateFlow<Map<String, GenerateView>> = MutableStateFlow(emptyMap()),
  /** Whether the agent of a thread can be asked for a message. */
  private val agentReady: (threadId: String) -> Boolean = { true },
) : JPanel(BorderLayout()), Disposable {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
  private val branchCount = JBLabel().apply { foreground = KitSwing.color(KitColor.InkMuted); font = KitSwingType().secondary }
  /** What a press of Review asks for: the scope, its base, the files and the scope's words, as the list shows them. */
  private var reviewAsk: (() -> Unit)? = null

  /** What Review is drawn for: the thread, the scope and its base; and how many files. */
  private var reviewFor: Pair<Triple<String, ChangeScope, String?>, Int>? = null

  /** How many files the list shows for the thread [threadId] in [scope] against [base]; null when it shows anything else. */
  internal fun reviewFilesNow(threadId: String, scope: ChangeScope, base: String?): Int? = reviewFor?.takeIf { it.first == askedFor(threadId, scope, base) }?.second

  /** What a review is of. The base counts for the branch alone: it is read later than the files, and is of no other scope. */
  private fun askedFor(threadId: String, scope: ChangeScope, base: String?) = Triple(threadId, scope, base.takeIf { scope == ChangeScope.BRANCH })

  /**
   * What `Review` says now, or null while it is not drawn. It is drawn in the window's header, at the right of the
   * scope, as an icon button ([j3.ui.windows.HeaderIconAction]). Only ever a press starts a review.
   */
  var reviewShown: ReviewShown? = null
    private set

  /** Told when [reviewShown] changed; set by the window. */
  var onReview: () -> Unit = {}

  /** For the dev commands: what the header's totals draw; set by the window. */
  var countSaid: () -> String = { "none" }

  /** For a dev run: whether the totals are visible and showing, and their words; set by the window. */
  var totalsSized: () -> String = { "none" }

  /** For the dev commands: where Review is drawn and presses it there when it can be pressed; set by the window. */
  var pressReviewInHeader: () -> String = { "none" }

  private val summaryLine = JPanel(BorderLayout()).apply {
    isOpaque = false
    add(JPanel(java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, KitSwing.space(KitSpace.s2), 0)).apply {
      isOpaque = false
      add(branchCount)
    }, BorderLayout.EAST)
  }

  /** Says Review for [threadId] with [files] of [scope] against [base]; not drawn for none ([threadId] null). */
  private fun showReview(threadId: String?, scope: ChangeScope, base: String?, files: Int) {
    val before = reviewShown
    reviewFor = threadId?.let { askedFor(it, scope, base) to files }
    if (threadId == null) {
      reviewShown = null
      reviewAsk = null
    }
    else {
      val words = scopeLabel(scope, base)
      val button = actions.reviewButton(threadId, files, words, scope)
      reviewShown = ReviewShown(if (button.tooltip == j3.review.REVIEW_OPEN) j3.review.REVIEW_OPEN else "Review", button.enabled, button.tooltip)
      reviewAsk = { actions.review(threadId, scope, base, files, words) }
    }
    if (reviewShown != before) onReview()
  }

  /** A press of Review: what it asks for as the list shows it now. */
  fun askReview() {
    if (reviewShown?.enabled == true) reviewAsk?.invoke()
  }

  /** For the dev commands: presses Review where it is drawn, when it can be pressed, and says what it says and where. */
  fun pressReview(): String {
    val shown = reviewShown ?: return "none"
    return "${shown.words} ${if (shown.enabled) "on" else "off"} '${shown.tooltip}' at ${pressReviewInHeader()}"
  }

  /** How Review looks in the header now: its icon, its words, and its tooltip ([reviewTooltip]); null while it is not drawn. */
  fun reviewLook(): j3.ui.windows.HeaderIconLook? = reviewShown?.let {
    j3.ui.windows.HeaderIconLook(AllIcons.Actions.Preview, it.words, reviewTooltip(it.words, it.enabled, it.tooltip), it.enabled, description = it.tooltip)
  }

  /** How Read again looks in the header now; null with no thread in front. */
  fun readLook(): j3.ui.windows.HeaderIconLook? = headerView(CHANGES_REFRESH)?.let { j3.ui.windows.HeaderIconLook(j3.ui.windows.J3Icons.Refresh, "Read again", it.hover) }

  /** How More looks in the header now; null with no thread in front. */
  fun moreLook(): j3.ui.windows.HeaderIconLook? = thread?.let { j3.ui.windows.HeaderIconLook(AllIcons.Actions.More, "More", "More") }

  /** What the header says of the changes, at its right ([headerTotals]); null while nothing is read. */
  var headerTotals: HeaderTotals? = null
    private set

  /** How many of the listed files are viewed, as a bar and a line. Drawn only when a file is viewed, as board 2 has it. */
  private val viewedBar = ViewedBar()
  private val viewedWords = JBLabel().apply { foreground = KitSwing.color(KitColor.InkMuted); font = KitSwingType().secondary }
  private val viewedPanel = JPanel(BorderLayout(0, KitSwing.space(KitSpace.s1))).apply {
    isOpaque = false
    border = changesInset(KitSpace.s2)
    add(viewedBar, BorderLayout.SOUTH)
    add(viewedWords, BorderLayout.CENTER)
    isVisible = false
  }

  /** Whether the folder was being read when the window was last filled. */
  private var lastBusy = false

  /** What this tab lists alone: the documents of a turn, or one file or folder; null while it lists every change. View state of this tab: gone with its thread. */
  private var filter: ChangesFilter? = null
  private val filterWords = JBLabel()
  private val filterCross = JBLabel("×").apply {
    foreground = KitSwing.color(KitColor.InkMuted)
    toolTipText = FILTER_OFF
    accessibleContext.accessibleName = FILTER_OFF
    horizontalAlignment = javax.swing.SwingConstants.CENTER
    preferredSize = java.awt.Dimension(KitSwing.space(KitSizes.ICON), KitSwing.space(KitSizes.ICON))
    cursor = java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR)
    addMouseListener(j3.ui.ReleaseClick(j3.ui.ReleaseClick.slop(), at = { Unit }) { _, _ -> showAllChanges() })
  }
  /** The chip of the filter, as the board `DocumentCard` draws it in the header: the words, and a cross that shows all changes again. */
  private val filterRow = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
    isOpaque = false
    border = changesInset(KitSpace.s0_5)
    add(JPanel(FlowLayout(FlowLayout.LEFT, KitSwing.space(KitSpace.s1_5), 0)).apply {
      isOpaque = false
      border = javax.swing.BorderFactory.createCompoundBorder(com.intellij.ui.RoundedLineBorder(KitSwing.color(KitColor.BorderStrong), KitSwing.space(KitRadius.card) * 2, 1), JBUI.Borders.empty(KitSpace.stroke.value.toInt(), KitSpace.s0_5, KitSpace.stroke.value.toInt(), 0))
      add(filterWords)
      add(filterCross)
    })
    isVisible = false
  }

  /**
   * `Show in Changes` of the card of a turn, or Commit File…, Commit Folder… and a folder's Show Changes of Files: the
   * tab lists what [shown] names alone, until the cross is pressed or another thread is in front. On the UI thread.
   */
  fun showDocuments(shown: ChangesFilter) {
    filter = shown
    render(threadState.value, lastBusy)
  }

  /** The thread that this tab shows now; null for none or a scratch one. On the UI thread. */
  fun frontThreadId(): String? = threadState.value?.takeIf { !it.scratch }?.threadId

  /** Puts the focus in the message box of Commit, with the caret at the end of the draft. On the UI thread. */
  fun focusCommitMessage() = commitArea.focusMessage()

  /** The cross of the chip, and a scope picked from the chat: every change is listed again. On the UI thread. */
  fun showAllChanges() {
    filter = filterAfterScopePicked(filter)
    render(threadState.value, lastBusy)
  }

  /** The name of the thread's folder [folder], for the chip of its top. */
  private fun topName(folder: String?): String = folder?.trimEnd('/')?.substringAfterLast('/').orEmpty()

  /** For the dev commands: what the chip says, or `none`. */
  fun describeFilter(): String = if (filterRow.isVisible) "${filterWords.text} [${filterCross.toolTipText}]" else "none"

  /** What [summaryLine] says, for whoever checks the window without looking at it. */
  private var summaryText = ""
  private val note = plainText()
  private val rows = CollectionListModel<ChangeRow>()
  private val list = object : JBList<ChangeRow>(rows) {
    /** The rows take the width of the viewport and cut their words: the list never scrolls sideways. */
    override fun getScrollableTracksViewportWidth(): Boolean = true
  }.apply {
    selectionMode = ListSelectionModel.SINGLE_SELECTION
    cellRenderer = ChangeRowView { grouped }
    emptyText.text = ""
    border = horizontalInset(KitSpace.s1_5)
    styleChangeList(this)
    transferHandler = object : javax.swing.TransferHandler() {
      override fun getSourceActions(c: javax.swing.JComponent): Int = COPY

      override fun createTransferable(c: javax.swing.JComponent): java.awt.datatransfer.Transferable? =
        thread?.folder?.let { folder -> changedFile(folder, selectedValue) }?.let { FilesTransferable(listOf(it), null, dragged = true) }
    }
    if (!java.awt.GraphicsEnvironment.isHeadless()) dragEnabled = true
  }

  /** Whether the files are listed in groups, one for each folder. Kept for the application. */
  var grouped: Boolean = changesGrouped()
    private set
  private val listScroll = JBScrollPane(list, javax.swing.ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER).apply { border = JBUI.Borders.empty() }
  /** Before the first read of the scope ends, and a read that failed (board `FilesStates`, section 3). */
  private val reading = ReadingView(10) { actions.refresh() }

  /** The thread and scope whose first read is awaited, and since when: the reading state shows once it ran [READING_SHOWN_AFTER_MS]. */
  private var readingOf: Pair<String, ChangeScope>? = null
  private var readingSince = 0L
  private val readingTimer = javax.swing.Timer(READING_SHOWN_AFTER_MS.toInt()) { showReadState(lastBusy) }.apply { isRepeats = false }

  /** Whether the header turns its mark: a refresh after the first read, which keeps the rows. */
  var headerTurning: Boolean = false
    private set

  /** What the list shows now, for a dev run. */
  fun readSaid(): String = if (reading.isShowing) reading.said else "list"

  /**
   * Before the first read of the scope ends: the turning mark, its words and the row shapes, and Review off. A read
   * that failed: its reason in amber with Try again. A later refresh keeps the rows, and the header turns its mark.
   */
  private fun showReadState(busy: Boolean) {
    val now = thread
    val listed = state
    if (now == null || listed == null) {
      readingOf = null
      setTurning(false)
      return
    }
    // A place of several repositories lists each as it is read; a later refresh turns the header's mark.
    now.repoChanges?.let { several ->
      readingOf = null
      setTurning(headerTurns(several.any { it.changes != null }, busy))
      return
    }
    val changes = when (listed.scope) {
      ChangeScope.SINCE_START -> now.sinceStart
      ChangeScope.THIS_TURN -> now.thisTurn
      ChangeScope.UNCOMMITTED -> now.uncommitted
      ChangeScope.BRANCH -> now.branchScope
    }
    val key = now.threadId to listed.scope
    if (readingOf != key) {
      readingOf = key
      readingSince = System.currentTimeMillis()
    }
    val ended = changes != null
    val words = if (listed.scope == ChangeScope.SINCE_START) Reading.SINCE_START else Reading.CHANGES
    // Rows or not, the list says the rest itself: only reading and a failure are this state's.
    val shown = listShown(ended, System.currentTimeMillis() - readingSince, 1, changes?.problem, words, now.project)
    if (shown == ListShown.Waiting && !readingTimer.isRunning) readingTimer.restart()
    setTurning(headerTurns(ended, busy))
    if (shown is ListShown.Reading || shown is ListShown.Failed) {
      reading.show(shown, since = readingSince)
      cards.show(center, READING)
    }
  }

  private fun setTurning(turning: Boolean) {
    if (turning == headerTurning) return
    headerTurning = turning
    onReview()
  }

  private val cards = CardLayout()
  private val center = JPanel(cards)
  private val message = plainText().apply { border = JBUI.Borders.empty(KitSpace.s4); foreground = KitSwing.color(KitColor.InkMuted) }

  private val status = plainText().apply { foreground = KitSwing.color(KitColor.InkMuted) }
  /** The line about junk files, above the bottom area: how many, and the two links. */
  private val junkWords = JBLabel().apply { foreground = KitSwing.color(KitColor.InkMuted); font = KitSwingType().secondary }
  private val junkToggleLink = com.intellij.ui.components.ActionLink("") { toggleJunk() }.apply { foreground = KitSwing.color(KitColor.Link); font = KitSwingType().secondary }
  private val junkIgnoreLink = com.intellij.ui.components.ActionLink(j3.changes.JUNK_IGNORE) { ignoreJunk() }.apply { foreground = KitSwing.color(KitColor.Link); font = KitSwingType().secondary }
  private val junkPanel = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
    border = changesInset(KitSpace.s1_5)
    fun dot() = JBLabel(" · ").apply { foreground = KitSwing.color(KitColor.InkMuted); font = KitSwingType().secondary }
    add(junkWords)
    add(dot())
    add(junkToggleLink)
    add(dot())
    add(junkIgnoreLink)
    isVisible = false
  }

  /** The lines of a `.gitignore` file that cover the junk of the list that is shown. */
  private var junkLines: List<String> = emptyList()
  /** The files a press of Commit takes: the listed files of the scope in front that have something uncommitted. */
  private var selection = j3.git.CommitSelection(emptyList(), emptyList(), null)

  /** The root of the one repository a press of Commit acts on, in a place of several; null for the folder of the thread. */
  private var commitRoot: String? = null

  /** Draws the commit area for [threadId] with what `Generate` shows for it, for the files of [selection] as it is now. */
  private fun showCommitArea(threadId: String, area: CommitAreaState, draft: CommitDraft) {
    val view = generates.value[threadId]
    val shown = when (generatedShow(view, commitRoot, selection.paths, draft.message)) {
      GeneratedShow.OFFER, GeneratedShow.FAILED -> view!!
      GeneratedShow.FILL -> {
        // Put into the box in one step with a look at it, after this drawing.
        // The repository and the files are looked at again when it runs: a change of either meanwhile leaves it offered there.
        com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater {
          if (thread?.threadId == threadId) actions.fillGenerated(threadId, commitRoot, selection.paths)
        }
        GenerateView()
      }
      GeneratedShow.NONE -> view?.takeIf { it.state is j3.git.GenerateState.Running } ?: GenerateView()
    }
    commitArea.show(area, draft, shown, selection.paths.size, agentReady(threadId))
  }

  /** The branch a push would send from the repository that the commit area names ([pushBranchIn]); null when there is none. */
  private var pushBranch: String? = null

  /** The commit area of board 1. It commits what the list shows. */
  private val commitArea = CommitArea(CommitAreaActions(
    commit = { andPush -> thread?.threadId?.let { id -> actions.commit(id, selection, andPush, commitRoot) } },
    generate = { thread?.threadId?.let { id -> actions.generate(id, selection, commitRoot) } },
    useGenerated = { thread?.threadId?.let { id -> actions.useGenerated(id) } },
    dismissGenerated = { thread?.threadId?.let { id -> actions.dismissGenerated(id) } },
    pickRepository = { root -> thread?.threadId?.let { id -> choices.choose(id) { it.copy(commitIn = root) } } },
    stop = { thread?.threadId?.let { id -> actions.stopCommit(id) } },
    drafted = { draft -> thread?.threadId?.let { id -> actions.draftCommit(id, draft, commitRoot) } },
  ))
  /** `Merge into main…` of the scope Branch, where board 2 has it, with the ⋮ menu at its right and one line under it. */
  private val mergeButton = j3.ui.diff.reviewButton("").apply { border = JBUI.Borders.empty(KitSpace.s1, KitSpace.s3); addActionListener { thread?.let { now -> now.branchBase?.let { base -> actions.askMerge(now.threadId, base) } } } }
  private val mergeMoreAction = object : com.intellij.openapi.project.DumbAwareAction("More options", null, AllIcons.Actions.More) {
    override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) { showMore(mergeMore) }
  }
  private val mergeMore: com.intellij.openapi.actionSystem.impl.ActionButton = com.intellij.openapi.actionSystem.impl.ActionButton(
    mergeMoreAction, mergeMoreAction.templatePresentation.clone(), "j3.Changes.Merge", com.intellij.openapi.actionSystem.ActionToolbar.DEFAULT_MINIMUM_BUTTON_SIZE,
  )
  private val mergeNote = plainText().apply { font = KitSwingType().secondary }
  private val mergeStop = com.intellij.ui.components.ActionLink("Stop") { thread?.threadId?.let { id -> actions.stopMerge(id) } }.apply {
    foreground = KitSwing.color(KitColor.Link)
    font = KitSwingType().secondary
    toolTipText = "Stop the merge. j3 then says what to look at in the folder of the base"
  }
  private val settleLink = com.intellij.ui.components.ActionLink(SETTLE_AFTER_MERGE) { thread?.threadId?.let { id -> actions.settle(id) } }.apply {
    foreground = KitSwing.color(KitColor.Link)
    font = KitSwingType().secondary
    toolTipText = "The thread is done: it moves to Settled"
  }
  private val mergeArea = JPanel(VerticalLayout(KitSpace.s2)).apply {
    isOpaque = false
    add(JPanel(BorderLayout()).apply {
      isOpaque = false
      add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { isOpaque = false; add(mergeButton) }, BorderLayout.WEST)
      add(mergeMore, BorderLayout.EAST)
    })
    add(JPanel(BorderLayout(KitSwing.space(KitSpace.s2), 0)).apply {
      isOpaque = false
      add(mergeNote, BorderLayout.CENTER)
      add(JPanel(FlowLayout(FlowLayout.RIGHT, 0, 0)).apply { isOpaque = false; add(mergeStop); add(settleLink) }, BorderLayout.EAST)
    })
    isVisible = false
  }

  /** Draws the merge button as [view] says; null takes it off. */
  private fun showMerge(view: MergeButton?) {
    mergeArea.isVisible = view != null
    if (view == null) return
    mergeButton.text = view.label
    mergeButton.isEnabled = view.enabled
    mergeButton.toolTipText = view.tooltip
    mergeNote.text = view.note.orEmpty()
    mergeNote.isVisible = view.note != null
    mergeNote.foreground = if (view.problem) KitSwing.color(KitColor.Danger) else KitSwing.color(KitColor.InkMuted)
    mergeStop.isVisible = view.running
    settleLink.isVisible = view.settle
  }

  /** The merge button and its line, for whoever checks the window without looking at it. */
  fun describeMerge(): String = if (!mergeArea.isVisible) "hidden" else
    "${mergeButton.text} ${if (mergeButton.isEnabled) "on" else "off"} '${mergeButton.toolTipText}' note='${mergeNote.text}'" +
    "${if (mergeStop.isVisible) " [Stop]" else ""}${if (settleLink.isVisible) " [${settleLink.text}]" else ""} more='${mergeMoreAction.templatePresentation.text}'"

  /** The Pull request block (boards `Review` and `Pulls` 4): its head with the chip and the base, then `Push & create PR…`, or `Open in browser` and when it was read. */
  private val pullChip = JBLabel().apply { font = KitSwingType().secondary }
  private val pullLine = JBLabel().apply { foreground = KitSwing.color(KitColor.InkMuted); font = KitSwingType().secondary }
  private val pullButton = j3.ui.diff.reviewButton(j3.pulls.PUSH_AND_CREATE, main = true).apply {
    border = JBUI.Borders.empty(KitSpace.s1, KitSpace.s3)
    toolTipText = "Push the branch and open a pull request"
    addActionListener { thread?.threadId?.let { id -> actions.ship(id, shipSelection()) } }
  }
  private var shownPullUrl: String? = null
  private val pullOpen = com.intellij.ui.components.ActionLink("Open in browser") { shownPullUrl?.takeIf { it.startsWith("https://github.com/") }?.let { actions.browse(it) } }.apply {
    foreground = KitSwing.color(KitColor.Link)
    font = KitSwingType().secondary
  }
  private val pullRead = JBLabel().apply { foreground = KitSwing.color(KitColor.InkMuted); font = KitSwingType().secondary }
  private val feedbackRow = FeedbackRow(project, scope) { threadState.value?.threadId }
  private val pullArea = JPanel(VerticalLayout(KitSpace.s2)).apply {
    isOpaque = false
    add(JPanel(BorderLayout(KitSwing.space(KitSpace.s2), 0)).apply {
      isOpaque = false
      add(JBLabel("Pull request").apply { foreground = KitSwing.color(KitColor.InkMuted); font = KitSwingType().secondary }, BorderLayout.WEST)
      add(JPanel(FlowLayout(FlowLayout.RIGHT, KitSwing.space(KitSpace.s1_5), 0)).apply { isOpaque = false; add(pullChip); add(pullLine) }, BorderLayout.EAST)
    })
    add(JPanel(BorderLayout()).apply {
      isOpaque = false
      add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { isOpaque = false; add(pullButton); add(pullOpen) }, BorderLayout.WEST)
      add(pullRead, BorderLayout.EAST)
    })
    isVisible = false
  }

  /** Draws the Pull request block of [now]'s thread, from what is known of its branch's pull request; nothing for a thread without a branch. In memory only. */
  private fun showPull(now: ThreadPanelState?) {
    val thread = now?.threadId?.let { j3.sessions.ThreadSessions.getInstance().store.get(it) }
    feedbackRow.display(thread?.takeUnless { now.scratch })
    val branch = thread?.branch
    pullArea.isVisible = thread != null && branch != null && now.scratch != true
    if (!pullArea.isVisible || thread == null) return
    // The base as the thread chose it; one it did not choose is said by the sheet, which asks git: no guess here.
    val block = j3.pulls.pullBlock(thread.pull, thread.pullAsked, thread.baseBranch, System.currentTimeMillis())
    pullChip.text = block.chip.orEmpty()
    pullChip.isVisible = block.chip != null
    pullChip.foreground = when (block.tone) {
      j3.pulls.PullTone.OPEN -> KitSwing.color(KitColor.Success)
      j3.pulls.PullTone.MERGED -> KitSwing.color(KitColor.PrMerged)
      j3.pulls.PullTone.CLOSED -> KitSwing.color(KitColor.Danger)
      else -> KitSwing.color(KitColor.InkMuted)
    }
    pullLine.text = block.line
    pullButton.isVisible = block.button != null
    shownPullUrl = block.openUrl
    pullOpen.isVisible = block.openUrl != null && block.button == null
    pullRead.text = block.readLine.orEmpty()
    pullRead.isVisible = block.readLine != null && block.button == null
    // Only the files of the thread's own folder: a selection of another repository of the place is not the thread's branch.
    actions.selectionShown(thread.id, shipSelection())
  }

  /** What a press of the sheet commits: the files the list shows of the thread's own folder; none when Commit acts on another repository. */
  private fun shipSelection(): j3.git.CommitSelection = if (commitRoot == null) selection else j3.git.CommitSelection(emptyList(), emptyList(), null)

  /** The Pull request block, for whoever checks the window without looking at it. */
  fun describePull(): String = if (!pullArea.isVisible) "hidden" else
    "chip='${if (pullChip.isVisible) pullChip.text else ""}' line='${pullLine.text}' button=${if (pullButton.isVisible) pullButton.text else "none"} open=${pullOpen.isVisible} read='${pullRead.text}'"

  private val pushText = plainText()
  private val pushConfirm = JButton("Push now").apply { addActionListener { thread?.threadId?.let { id -> shownAsking?.let { shown -> actions.confirmPush(id, shown) } } } }
  private val pushDismiss = JButton("Cancel").apply { addActionListener { thread?.threadId?.let { id -> actions.dismissPush(id) } } }
  private val pullRequest = JButton("Create pull request").apply { addActionListener { shownLink?.let { actions.browse(it) } } }
  private val pushButtons = JPanel(FlowLayout(FlowLayout.LEFT, KitSwing.space(KitSpace.s1_5), 0))
  private val branchLine = BranchLine()

  /** The push that the window shows and asks about, as it was drawn. */
  private var shownAsking: j3.git.PushState.Asking? = null

  /** The pull request page of the push that is shown as done. */
  private var shownLink: String? = null

  private var state: ChangesTabState? = null
  private var thread: ThreadPanelState? = null

  /** True while the list is filled from the state: a selection made then is not the user's. */
  private var filling = false

  /** The thread and the selected file that the list was last filled for. */
  private var filledFor: Pair<String?, String?>? = null

  init {
    val top = JPanel(VerticalLayout(KitSpace.s1)).apply {
      add(filterRow)
      add(summaryLine.apply { border = changesInset(KitSpace.s0_5) })
      add(viewedPanel)
      add(note.apply { border = horizontalInset(KitSpace.s3) })
    }
    center.add(message, MESSAGE)
    center.add(listScroll, LIST)
    center.add(reading, READING)
    // As board 1 draws the bottom of Changes: a line above, 10 by 12 px around, 8 px between the parts.
    val bottom = JPanel(VerticalLayout(KitSpace.s2)).apply {
      border = JBUI.Borders.compound(JBUI.Borders.customLineTop(KitSwing.color(KitColor.Border)), JBUI.Borders.empty(KitSpace.s3, KitSpace.s3))
      add(commitArea)
      add(mergeArea)
      add(pullArea)
      add(feedbackRow)
      add(status)
      add(pushText)
      add(pushButtons.apply {
        add(pushConfirm)
        add(pullRequest)
        add(pushDismiss)
      })
      add(branchLine)
    }
    add(top, BorderLayout.NORTH)
    add(center, BorderLayout.CENTER)
    add(JPanel(BorderLayout()).apply {
      add(junkPanel, BorderLayout.NORTH)
      add(bottom, BorderLayout.CENTER)
    }, BorderLayout.SOUTH)

    // A click on a file opens its diff, and a click on a group opens or closes the group. The arrow keys only pick a row.
    // On the release, along the whole row: a click that moved a pixel still acts, on the row it began on.
    val rowClick = j3.ui.ReleaseClick(j3.ui.ReleaseClick.slop(), at = { point ->
      list.locationToIndex(point).takeIf { it >= 0 && list.getCellBounds(it, it)?.let { cell -> point.y >= cell.y && point.y < cell.y + cell.height } == true }?.let { rows.getElementAt(it) }
    }) { row, _ -> activate(row) }
    list.addMouseListener(rowClick)
    list.addMouseMotionListener(rowClick)
    installChangeHover(list)
    // The tooltip of a row comes from its renderer: the status word over the letter.
    javax.swing.ToolTipManager.sharedInstance().registerComponent(list)
    // Enter does what a click does. A group also opens and closes with the arrows and with Space, as a folder of a tree does.
    fun onKey(key: Int, act: (ChangeRow) -> Unit) = list.registerKeyboardAction(
      { list.selectedValue?.let(act) }, javax.swing.KeyStroke.getKeyStroke(key, 0), javax.swing.JComponent.WHEN_FOCUSED,
    )
    onKey(java.awt.event.KeyEvent.VK_ENTER) { activate(it) }
    onKey(java.awt.event.KeyEvent.VK_SPACE) { if (it is ChangeRow.File) Unit else activate(it) }
    onKey(java.awt.event.KeyEvent.VK_LEFT) { (it as? ChangeRow.Folder)?.takeIf { group -> group.open }?.let { group -> toggle(group.key) } }
    onKey(java.awt.event.KeyEvent.VK_RIGHT) { (it as? ChangeRow.Folder)?.takeIf { group -> !group.open }?.let { group -> toggle(group.key) } }
    list.addMouseListener(object : com.intellij.ui.PopupHandler() {
      override fun invokePopup(comp: Component, x: Int, y: Int) {
        val at = list.locationToIndex(java.awt.Point(x, y)).takeIf { it >= 0 && list.getCellBounds(it, it)?.contains(x, y) == true } ?: return
        val file = rows.getElementAt(at) as? ChangeRow.File ?: return
        list.selectedIndex = at
        val group = com.intellij.openapi.actionSystem.DefaultActionGroup()
        for ((label, act) in rowMenu(file)) group.add(object : com.intellij.openapi.project.DumbAwareAction(label) {
          override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) = act()
        })
        ActionManager.getInstance().createActionPopupMenu(ROW_MENU, group).component.show(comp, x, y)
      }
    })
    addHierarchyListener { event ->
      if (event.changeFlags and java.awt.event.HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) render(threadState.value, lastBusy)
    }
    // The header draws its icons or its menu by the width of the window: it is asked again when the width changes.
    addComponentListener(object : java.awt.event.ComponentAdapter() {
      override fun componentResized(e: java.awt.event.ComponentEvent) = com.intellij.ide.ActivityTracker.getInstance().inc()
    })
    scope.launch {
      combine(threadState, choices.changes, refreshing, pushes) { thread, _, busy, _ -> thread to busy }.collect { (thread, busy) -> render(thread, busy) }
    }
    // The commit area follows what is typed for the thread, where its commit is, and what is known of its last commit.
    scope.launch {
      kotlinx.coroutines.flow.merge(choices.commitDrafts, commits, amends, merges, generates, project.service<j3.ui.ThreadsController>().projectFilter).collect { render(threadState.value, lastBusy) }
    }
    commitArea.registerKeys(this)
    status.isVisible = false
  }

  /** Says [text] in the line under the commit area. An empty line takes no room. */
  private fun say(text: String) {
    status.text = text
    status.isVisible = text.isNotEmpty()
  }

  /** The ⋮ menu of the commit area, under its button: what the board draws no button for. */
  fun showMore(under: javax.swing.JComponent) {
    openMore(under)
  }

  /** The menu most recently opened by [showMore], for a dev run to look at. */
  internal var lastMore: com.intellij.openapi.ui.popup.ListPopup? = null

  private fun openMore(under: javax.swing.JComponent) {
    val now = thread ?: return
    val group = com.intellij.openapi.actionSystem.DefaultActionGroup()
    for (entry in moreEntries()) group.add(moreAction(now, entry))
    val context = com.intellij.ide.DataManager.getInstance().getDataContext(under)
    val popup = j3.ui.selectPopup(null, group, context, showDisabled = true)
    lastMore = popup
    popup.showUnderneathOf(under)
  }

  /** What the More menu is now, for a dev run: whether it is shown, and where. */
  internal fun moreMenuSaid(): String = lastMore?.let { popup ->
    val where = try { popup.content.locationOnScreen.let { "${it.x},${it.y}" } } catch (_: Exception) { "not on screen" }
    "shown=${popup.isVisible} at=$where size=${popup.size.width}x${popup.size.height} anchor=${moreAnchor()?.let { if (it.isShowing) "${it.locationOnScreen.x},${it.locationOnScreen.y}" else "not showing" }}"
  } ?: "none opened (thread=${thread != null})"

  /** The entries of the More menu now: the ticks are the list's grouping and the commit area's Amend. */
  private fun moreEntries(): List<MoreEntry> = changesMore(pushBranch, grouped, commitArea.amendTicked())

  /** The leading icon of an entry of the More menu. */
  private fun moreIcon(key: MoreKey): javax.swing.Icon = when (key) {
    MoreKey.GROUP -> AllIcons.Actions.GroupByPackage
    MoreKey.EXPAND_ALL -> AllIcons.Actions.Expandall
    MoreKey.COLLAPSE_ALL -> AllIcons.Actions.Collapseall
    MoreKey.AMEND -> AllIcons.Actions.Edit
    MoreKey.PUSH -> AllIcons.Vcs.Push
    MoreKey.GIT_LOG -> j3.ui.windows.J3Icons.GitLog
    MoreKey.COMMIT_WINDOW -> AllIcons.Actions.Commit
  }

  /** What each entry of the More menu does, for [now]. */
  private fun moreHandlers(now: ThreadPanelState) = MoreHandlers(
    group = { performHeader(CHANGES_GROUP) },
    expandAll = { performHeader(CHANGES_EXPAND_ALL) },
    collapseAll = { performHeader(CHANGES_COLLAPSE_ALL) },
    amend = { commitArea.tickAmend(!commitArea.amendTicked()) },
    // j3 shows what goes where and asks first: the push is of the repository that the commit area names.
    push = { actions.askPush(now.threadId, commitRoot) },
    gitLog = { actions.gitLog() },
    commitWindow = { actions.openCommitWindow() },
  )

  /** The items of the More menu now, each with whether it can run and why not. */
  private fun moreItemsNow(): List<MoreItem> {
    val views = mapOf(MoreKey.GROUP to CHANGES_GROUP, MoreKey.EXPAND_ALL to CHANGES_EXPAND_ALL, MoreKey.COLLAPSE_ALL to CHANGES_COLLAPSE_ALL)
      .mapNotNull { (key, id) -> headerView(id)?.let { key to it } }.toMap()
    return moreItems(moreEntries(), views, commitArea.amendEnabled())
  }

  /** The menu item of [entry]: a separator, an item with a tick, or a plain item; dim, with its reason as the hint, when it cannot run. */
  private fun moreAction(now: ThreadPanelState, entry: MoreEntry): com.intellij.openapi.actionSystem.AnAction {
    val key = entry.key ?: return com.intellij.openapi.actionSystem.Separator.getInstance()
    val icon = moreIcon(key)
    val handlers = moreHandlers(now)
    fun enable(e: com.intellij.openapi.actionSystem.AnActionEvent) {
      val item = moreItemsNow().firstOrNull { it.entry.key == key }
      e.presentation.isEnabled = item?.enabled != false
      e.presentation.description = item?.reason
    }
    if (entry.checked == null) return object : com.intellij.openapi.project.DumbAwareAction(entry.label, null, icon) {
      override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.EDT
      override fun update(e: com.intellij.openapi.actionSystem.AnActionEvent) = enable(e)
      override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) = handlers.run(key)
    }
    return object : com.intellij.openapi.project.DumbAwareToggleAction(entry.label, null, icon) {
      override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.EDT
      override fun update(e: com.intellij.openapi.actionSystem.AnActionEvent) {
        super.update(e)
        enable(e)
      }
      override fun isSelected(e: com.intellij.openapi.actionSystem.AnActionEvent): Boolean = moreEntries().firstOrNull { it.key == key }?.checked == true
      override fun setSelected(e: com.intellij.openapi.actionSystem.AnActionEvent, state: Boolean) = handlers.run(key)

      // The platform ticks the item after setSelected. A refused change leaves the draft as it was: the tick is read from it again.
      override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) {
        handlers.run(key)
        com.intellij.openapi.actionSystem.Toggleable.setSelected(e.presentation, isSelected(e))
      }
    }
  }

  /** The labels of the More menu, for whoever checks the window without looking at it. */
  fun describeMore(): List<String> = if (thread == null) emptyList() else moreEntries().filter { it.key != null }.map { it.label }

  /** The commit area, for the dev commands. */
  fun commitArea(): CommitArea = commitArea

  override fun dispose() {
    scope.cancel()
    removeAll()
  }

  /** The name of the project the chooser is on; null on all projects and on threads without a project. */
  private fun chosenProject(): String? {
    val threads = project.service<j3.ui.ThreadsController>()
    val filter = threads.projectFilter.value ?: return null
    return if (filter == j3.ui.SCRATCH_PROJECT) null else threads.currentProjectName()
  }

  /** The title of the thread the tab is about; null while it shows its empty state. For the dev commands. */
  fun shownThreadName(): String? = thread?.title

  /** The id of the thread the tab is about; null while it shows its empty state. For the dev commands. */
  fun shownThreadId(): String? = thread?.threadId

  /**
   * For a dev run: the pointer moved over the row of [path], near the right end of the row, as the window gets it: the
   * move goes through the event queue, where the platform's hover service sees it. Says the row it was sent to.
   */
  internal fun hoverForDev(path: String): String {
    val index = rows.items.indexOfFirst { it is ChangeRow.File && it.change.path == path }.takeIf { it >= 0 } ?: return "no row"
    // In sight first: the hover service does not know what the scroll pane hides.
    list.ensureIndexIsVisible(index)
    val cell = list.getCellBounds(index, index) ?: return "no bounds"
    j3.ui.postPointerMoveForDev(list, cell.x + cell.width - KitSwing.space(KitSpace.s2), cell.y + cell.height / 2)
    return "row=$index width=${cell.width} of ${list.width}"
  }

  /** For a dev run: switches Amend on or off in the commit area, as the More menu's entry does. */
  internal fun amendForDev(on: Boolean) = commitArea.tickAmend(on)

  /** The button of the window's header that opens the More menu: a dev run opens the menu under it, as a press does. */
  internal var moreAnchor: () -> javax.swing.JComponent? = { null }

  /** For a dev run: opens the More menu of the commit area. It opens under its button in the header, or under the tab when there is none. */
  internal fun moreForDev() = showMore(moreAnchor() ?: this)

  /** For a dev run: the row the list has as hovered. */
  internal fun hoveredForDev(): Int = changeHovered(list)

  /** A line for whoever checks the tab without looking at it. */
  fun describe(): String =
    "files=${state?.files?.map { it.path }.orEmpty()} rows=${describeRows()} grouped=$grouped header=[${describeHeader()}] selected=${state?.selected} scope=${state?.scope} scopes=${scopeMenu()?.let { menu -> "${menu.label} of ${menu.entries.map { scopeLabel(it, menu.base) }}" }} summary='$summaryText' " +
    "note=${state?.note} viewed='${viewedWords.text}' bar=${if (viewedPanel.isVisible) "%.2f".format(java.util.Locale.ROOT, viewedBar.share) else "none"} junk='${describeJunk()}' " +
    "push='${pushText.text}' branch='${branchLine.whole}' commitArea=[${commitArea.describe()}] merge=[${describeMerge()}] more=${describeMore()} message='${message.text}' status='${status.text}'"

  /** The rows of the list, each as a word: a group as `[label count]` with `+` when it is closed, a file as its name and counts. */
  fun describeRows(): List<String> = rows.items.map { row ->
    when (row) {
      is ChangeRow.Folder -> "[${row.label} ${row.count}${if (row.open) "" else " +"} ${folderTone(row.label).name.lowercase()}]"
      is ChangeRow.File -> listOfNotNull(row.name, if (row.viewed) "✓" else null, changeCounts(row.change).first, changeCounts(row.change).second, changeWord(row.change)).joinToString(" ")
      is ChangeRow.Repo -> "<${row.label}${row.note?.let { ": $it" }.orEmpty()}${if (row.open) "" else " +"}>"
      is ChangeRow.Pointer -> "${if (row.ticked) "☑" else "☐"} ${row.text} (${row.path})"
    }
  }

  /**
   * The header: how the scopes are drawn, then Read again and the folding entries of the More menu.
   * Each shows its id without the prefix, whether it can run, and its tooltip.
   */
  fun describeHeader(): String =
    "${scopeControl().name.lowercase()} at $width: " + CHANGES_HEADER_IDS.mapNotNull { headerView(it) }.joinToString(", ") { "${it.id.removePrefix("j3.Changes.")} ${if (it.enabled) "on" else "off"} '${it.hover}'" }

  /** What the scopes of the header are drawn as ([headerControl]): always the select. */
  fun scopeControl(): j3.ui.Control = headerControl()

  /** For the dev commands: what the header's scopes draw; set by the window. */
  var scopeSaid: () -> List<String> = { emptyList() }

  /** The header action [id] as it is drawn now: Read again, or an entry of the More menu. Null when it is not drawn. */
  fun headerView(id: String): ActionView? = changesHeaderActions(thread != null, grouped, groupKeys(state?.files.orEmpty()).size, changesShortcuts(CHANGES_HEADER_IDS)).firstOrNull { it.id == id }

  /** Does what the action [id] of the header does. The caller has checked that it can run. */
  fun performHeader(id: String) {
    val now = thread
    when (id) {
      CHANGES_REFRESH -> refresh()
      CHANGES_GROUP -> {
        grouped = !grouped
        com.intellij.ide.util.PropertiesComponent.getInstance().setValue(CHANGES_GROUPED_KEY, grouped.toString())
      }
      CHANGES_EXPAND_ALL -> now?.let { choices.choose(it.threadId) { choice -> choice.copy(collapsed = emptySet()) } }
      // In a place of several repositories the groups are known by their keys in the list: each head, and each group under it.
      CHANGES_COLLAPSE_ALL -> now?.let {
        val keys = if (it.repoChanges == null && it.others.isEmpty()) groupKeys(state?.files.orEmpty()) else rows.items.mapNotNullTo(LinkedHashSet()) { row -> (row as? ChangeRow.Folder)?.key ?: (row as? ChangeRow.Repo)?.let { head -> repoKey(head.root) } }
        choices.choose(it.threadId) { choice -> choice.copy(collapsed = keys) }
      }
    }
    render(threadState.value, lastBusy)
  }

  /** Fills the bar and the line of the viewed files: [viewed] of the [total] files that are listed. */
  private fun showViewed(viewed: Int, total: Int) {
    viewedPanel.isVisible = viewed > 0
    viewedBar.share = j3.review.viewedShare(viewed, total)
    viewedWords.text = if (viewed > 0) j3.review.viewedText(viewed, total) else ""
    viewedBar.repaint()
  }

  /** Marks the file at [path] of the thread that is shown as viewed, or takes the mark back. */
  fun setViewed(path: String, viewed: Boolean) {
    thread?.threadId?.let { actions.setViewed(it, path, viewed) }
  }

  /** The line about junk as it is drawn: its words and its links; empty when it is not drawn. */
  fun describeJunk(): String = if (!junkPanel.isVisible) "" else "${junkWords.text} · ${junkToggleLink.text} · ${junkIgnoreLink.text}"

  /** Fills the line about junk for the list that is shown. */
  private fun showJunk(changes: j3.changes.ThreadChanges?, shown: Boolean) {
    val words = changes?.takeIf { it.problem == null }?.let { j3.changes.junkText(it.junk, shown) }
    junkLines = if (words == null) emptyList() else changes.junkLines
    junkWords.text = words.orEmpty()
    junkToggleLink.text = j3.changes.junkToggle(shown)
    junkPanel.isVisible = words != null
  }

  /** Lists the junk files with the others, or takes them out again. For this thread, until the app ends. */
  fun toggleJunk() {
    val id = thread?.threadId ?: return
    choices.choose(id) { it.copy(showJunk = !it.showJunk) }
    actions.refresh()
  }

  /**
   * Writes the lines that cover the junk into the `.gitignore` file of the thread's folder, off the UI thread, and
   * reads the folder again: git ignores the junk then, and the file itself is a change. Nothing is staged.
   */
  fun ignoreJunk() {
    val now = thread ?: return
    val lines = junkLines.takeIf { it.isNotEmpty() } ?: return
    scope.launch {
      // Asked where it is written: the window can be gone when the write ends.
      val wrote = withContext(Dispatchers.IO) {
        try { j3.changes.addToGitignore(Path.of(now.folder), lines) } finally { j3.changes.FolderAsks.getInstance().ask(now.folder, j3.changes.AskWhy.J3_WROTE) }
      }
      if (thread?.threadId == now.threadId) say(j3.changes.gitignoreNote(wrote))
      actions.refresh()
    }
  }

  /** What a click and Enter do on a row: a file opens its diff, and a group opens or closes. */
  private fun activate(row: ChangeRow) {
    when (row) {
      is ChangeRow.Folder -> toggle(row.key)
      // A file of any repository of the place opens in the diff tab of the thread: it is compared in its own repository.
      is ChangeRow.File -> openDiff(row.change.path)
      is ChangeRow.Repo -> toggle(repoKey(row.root))
      is ChangeRow.Pointer -> thread?.threadId?.let { id -> choices.choose(id) { it.copy(pointersOff = toggled(it.pointersOff, pointerKey(row.root, row.path))) } }
    }
  }

  /** Chooses the file at [path] for the thread that is shown and brings the diff tab of the thread to the front. */
  fun openDiff(path: String) {
    val id = thread?.threadId ?: return
    choices.choose(id) { it.copy(selected = path, notice = null) }
    actions.openDiff(id)
  }

  private fun toggle(key: String) {
    val id = thread?.threadId ?: return
    choices.choose(id) { it.copy(collapsed = toggled(it.collapsed, key)) }
  }

  /** What the menu of the row of a file offers, in its order: each with what it does. */
  private fun rowMenu(row: ChangeRow.File): List<Pair<String, () -> Unit>> {
    val path = row.change.path
    return listOfNotNull(
      "Open Diff" to { openDiff(path) },
      // A file that is gone has nothing to open.
      ("Open in Editor" to { openInEditor(path) }).takeIf { row.change.kind != ChangeKind.DELETED },
      (if (row.viewed) "Mark as Not Viewed" else "Mark as Viewed") to { setViewed(path, !row.viewed) },
      "Copy Path" to { thread?.let { com.intellij.openapi.ide.CopyPasteManager.getInstance().setContents(java.awt.datatransfer.StringSelection(Path.of(it.folder, path).toString())) }; Unit },
    )
  }

  /** The labels of the menu of the row of [path], for whoever checks the window without looking at it. */
  fun describeRowMenu(path: String): List<String> = rows.items.filterIsInstance<ChangeRow.File>().firstOrNull { it.change.path == path }?.let { row -> rowMenu(row).map { it.first } }.orEmpty()

  /** The scope drop-down of the header, for the thread that is shown. Null when there is none: no thread, or one with no repository. */
  fun scopeMenu(): ScopeMenu? = thread?.let { now ->
    state?.let { listed -> ScopeMenu(listed.scopeLabel, scopesIn(now.folder, now.repos, now.turnSnapshot, listed.base), listed.base) }
  }

  /** What the scope chip says under the pointer. */
  fun scopeTip(): String = thread?.let { scopeTip(it.folder, it.repos) } ?: "Which changes are listed"

  /** The scope that is shown now: the scope of the list. */
  fun scopeShownNow(): ChangeScope? = state?.scope

  /** Told after each fill of the window: the chip of the header then says the scope of the list at once. */
  var onFilled: () -> Unit = {}

  /** Reads the folder of the thread in front again. */
  fun refresh() = actions.refresh()

  /** Fills the line under the header, and the totals in the header. */
  private fun showSummary(summary: ChangesSummary?, busy: Boolean) {
    branchCount.text = summary?.branch.orEmpty()
    summaryText = listOfNotNull(summary?.files, summary?.added, summary?.removed, summary?.branch).joinToString(" ")
    summaryLine.isVisible = belowHeader(summary, busy).isNotEmpty()
    val totals = headerTotals(summary)
    if (totals != headerTotals) {
      headerTotals = totals
      onReview()
    }
  }

  fun pickScope(scope: ChangeScope) {
    val id = thread?.threadId ?: return
    choices.choose(id) { it.copy(scope = scope, notice = null) }
    // The other scope may not be read yet.
    actions.refresh()
  }

  /** Shows where the push of the thread is, with the buttons that fit: every line names the branch, the remote and its address. */
  private fun showPush(now: ThreadPanelState?) {
    // One look at the state: the button confirms the push that the line names, and no other.
    val pushState = now?.let { pushes.value[it.threadId] ?: j3.git.PushState.Idle }
    shownAsking = pushState as? j3.git.PushState.Asking
    val line = pushState?.let { pushLine(it) }
    pushText.text = line?.text.orEmpty()
    pushText.isVisible = line != null
    pushText.foreground = if (line?.problem == true) KitSwing.color(KitColor.Danger) else KitSwing.color(KitColor.Ink)
    pushConfirm.isVisible = line?.confirm == true
    shownLink = line?.link
    pullRequest.isVisible = line?.link != null
    pushDismiss.isVisible = line?.dismiss != null
    pushDismiss.text = line?.dismiss ?: "Close"
    pushButtons.isVisible = line != null && (line.confirm || line.dismiss != null || line.link != null)
    branchLine.say(now?.branch, j3.git.branchStateText(now?.branchState))
    branchLine.isVisible = branchLine.whole.isNotEmpty()
  }

  private fun render(thread: ThreadPanelState?, busy: Boolean) {
    renderAll(thread, busy)
    showReadState(busy)
    // Said after everything else of the window: the files the sheet takes are those the list shows now.
    try {
      renderRest(thread)
    }
    finally {
      showPull(thread)
    }
  }

  private fun renderRest(thread: ThreadPanelState?) {
    // While the documents of a turn are listed alone there is no Commit: it would take files that are not listed.
    if (!commitShown(filter)) {
      selection = j3.git.CommitSelection(emptyList(), emptyList(), null)
      commitArea.show(CommitAreaState(shown = false, commit = false, pushShown = false, amend = false, note = null, problem = false, running = false), CommitDraft())
      showMerge(null)
      say(FILTER_NO_COMMIT)
      saidFilter = true
    }
    else if (saidFilter) {
      say("")
      saidFilter = false
    }
  }

  /** Whether the line under Commit says [FILTER_NO_COMMIT] now. */
  private var saidFilter = false

  private fun renderAll(thread: ThreadPanelState?, busy: Boolean) {
    lastBusy = busy
    val before = this.thread
    this.thread = thread?.takeIf { !it.scratch }
    val now = this.thread
    // The filter is of the thread it was asked for: with another thread in front it is dropped.
    filter = filterFor(filter, now?.threadId, now?.folder)
    val turn = filter
    filterRow.isVisible = turn != null
    filterWords.text = turn?.let { filterChip(it, topName(now?.folder)) }.orEmpty()
    filterRow.toolTipText = turn?.let { filterTip(it) }
    filterWords.toolTipText = filterRow.toolTipText
    showPush(now)
    // Nothing of the thread that was shown stays.
    if (before?.threadId != now?.threadId) say("")
    if (now == null) {
      state = null
      fill(emptyList(), null)
      showSummary(null, false)
      showReview(null, ChangeScope.UNCOMMITTED, null, 0)
      showJunk(null, false)
      showViewed(0, 0)
      note.text = ""
      note.isVisible = false
      selection = j3.git.CommitSelection(emptyList(), emptyList(), null)
      showMerge(null)
      commitArea.show(CommitAreaState(shown = false, commit = false, pushShown = false, amend = false, note = null, problem = false, running = false), CommitDraft())
      message.text = j3.ui.windows.changesEmptyText(thread != null, thread?.scratch == true, chosenProject()).orEmpty()
      cards.show(center, MESSAGE)
      onFilled()
      return
    }
    val choice = choices.choiceOf(now.threadId)
    val several = now.repoChanges
    if (several != null) {
      renderSeveral(now, several, choice, busy)
      return
    }
    commitRoot = null
    junkIgnoreLink.isVisible = true
    val scope = scopeShown(choice.scope, now.turnSnapshot, now.branchBase)
    val changes = when (scope) {
      ChangeScope.SINCE_START -> now.sinceStart
      ChangeScope.THIS_TURN -> now.thisTurn
      ChangeScope.UNCOMMITTED -> now.uncommitted
      ChangeScope.BRANCH -> now.branchScope
    }
    // A file of another repository of the place is chosen: it is no file of the thread's own list, and the list does not say so.
    val elsewhere = j3.ui.diff.diffSource(choice.selected, now.folder, scope, null, now.others) != null
    val state = changesTabState(scope, changes, choice.selected.takeIf { !elsewhere }, choice.notice, now.branchBase, now.project).let { if (elsewhere) it.copy(selected = choice.selected) else it }
    this.state = state
    showSummary(changesSummary(state.scope, changes, now.sinceStart), busy || changes == null)
    // Review stays off until the read ends.
    showReview(now.threadId, scope, now.branchBase, if (changes != null && changes.problem == null) state.files.size else 0)
    // A path that another repository lists too is shown once, under that repository.
    val unfiltered = j3.ui.diff.withoutShadowed(changes, now.folder, now.others)?.takeIf { it.problem == null }?.files ?: state.files
    val ownFiles = if (turn == null) unfiltered else filterChanges(unfiltered, turn)
    // With the filter on and none of its documents listed, the tab says so in place of an empty list.
    // The documents in the other repositories of the folder, by their paths from its top.
    val besideOfTurn = if (turn == null) emptyList() else filterRepoChanges(now.others, now.folder, turn)
    // With the filter on the line counts what is listed, among all that changed.
    if (turn != null && changes != null && changes.problem == null) {
      val beside = besideOfTurn.flatMap { it.changes?.files.orEmpty() }
      val counted = changes.uncounted == 0 && besideOfTurn.all { (it.changes?.uncounted ?: 0) == 0 }
      // All that changed, each file once: one that another repository lists too is counted there, as it is shown.
      val all = filteredTotal(unfiltered.size, changes.notListed, changes.unnamed, j3.changes.repoFileCount(now.others))
      showSummary(filteredSummary(ownFiles + beside, all, counted, unit = turn !is ChangesFilter.Path), busy)
    }
    val anyChange = unfiltered.isNotEmpty() || now.others.any { !it.changes?.files.isNullOrEmpty() }
    // A path in a repository beside whose read failed: not known, never "no change".
    val pathUnread = (turn as? ChangesFilter.Path)?.let { pathNotRead(it, now.folder, now.others) } == true
    val said = if (state.problem) state.note
    else if (pathUnread) WHY_CHANGES_FAILED
    else filteredNote(turn, ownFiles.isEmpty() && besideOfTurn.isEmpty(), filterEmptySaid(turn, anyChange, read = changes != null), state.note, uncommitted = scope == ChangeScope.UNCOMMITTED, top = topName(now.folder))
    note.text = said.orEmpty()
    note.isVisible = said != null
    note.foreground = if (state.problem || pathUnread) KitSwing.color(KitColor.Danger) else KitSwing.color(KitColor.InkMuted)
    // The thread's own files, with the moved pointers of its submodules above them, and a head for each other repository under them.
    val pointers = now.ownPointers.map { ChangeRow.Pointer(now.folder, it.path, j3.changes.pointerText(it), pointerKey(now.folder, it.path) !in choice.pointersOff) }
    val beside = if (now.others.isEmpty()) emptyList() else repoRows(now.others, now.repos, now.folder, grouped, choice.collapsed, now.viewed, choice.pointersOff)
    // With the filter on, the documents of the turn alone: no pointer and no other repository.
    if (turn != null) fill(changeTree(ownFiles, grouped, choice.collapsed, now.viewed) + (if (besideOfTurn.isEmpty()) emptyList() else repoRows(besideOfTurn, now.repos, now.folder, grouped, choice.collapsed, now.viewed, choice.pointersOff)), state.selected)
    else fill(pointers + changeTree(ownFiles, grouped, choice.collapsed, now.viewed) + beside, state.selected)
    showViewed(state.files.count { it.path in now.viewed }, state.files.size)
    showJunk(changes, choice.showJunk)
    val draft = choices.commitDraftOf(now.threadId)
    // The repository a press of Commit acts on. The thread's own, as for a thread in one repository, unless another
    // one of the place has something uncommitted and is picked, or is the repository of the row the user stands on.
    val own = j3.changes.ownRepo(now.folder, now.repos)
    val ownRead = own?.let { j3.changes.RepoChanges(it, now.branch ?: now.headBranch, changes, now.ownPointers) }
    val all = listOfNotNull(ownRead) + now.others
    val standing = (list.selectedValue as? ChangeRow.File)?.let { Path.of(now.folder, it.change.path).form() } ?: (list.selectedValue as? ChangeRow.Pointer)?.root
    val path = turn as? ChangesFilter.Path
    // With a path filter the commit acts in the repository that holds the path: the thread's own, or one beside.
    val pathRoot = path?.let { repoOfPath(now.folder, it.path, now.others.map { other -> other.repo.root }) }
    val choosing = own != null && (pathRoot != null || j3.changes.commitChoices(now.others).isNotEmpty() || (choice.commitIn != null && choice.commitIn != now.folder))
    val target = if (path != null) now.others.firstOrNull { it.repo.root == pathRoot }?.repo ?: own
    else if (choosing && own != null) j3.changes.targetBesideOwn(own, now.others, standing, choice.commitIn) else null
    val ofTarget = now.others.firstOrNull { it.repo.root == target?.root }
    val amendOf = amends.value[now.threadId]
    showMerge(mergeFor(mergeButton(scope, now.branch, now.branchBase, changes?.takeIf { scope == ChangeScope.BRANCH && it.problem == null }?.ahead, merges.value[now.threadId] ?: j3.git.MergeState.Idle), ownTarget = ofTarget == null))
    if (ofTarget != null && own != null) {
      // Another repository of the place: its own uncommitted files, and nothing of the thread's. It has no scope but Uncommitted.
      commitRoot = ofTarget.repo.root
      pushBranch = pushBranchIn(commitRoot, now.branch, ofTarget.branch)
      selection = if (path == null) j3.changes.repoSelection(ofTarget, pointersOffIn(choice, ofTarget.repo.root))
      else filteredSelection(besideOfTurn.firstOrNull { it.repo.root == ofTarget.repo.root }?.changes?.files.orEmpty(), ofTarget.changes)
      val area = commitAreaState(
        commitScope(scope, ownTarget = false), scratch = false, selection, draft.message, draft.amend, amendRefusalFor(draft.amend, amendOf, commitRoot), turnRuns = now.running,
        branch = pushBranch, state = commits.value[now.threadId] ?: j3.git.CommitState.Idle, pathLine = path?.let { pathCommitLine(it, selection.paths.size, pushBranch, topName(now.folder)) },
      )
      showCommitArea(now.threadId, inRepository(area, ofTarget.repo, j3.changes.choicesBesideOwn(own, now.others), now.repos, j3.changes.submoduleFirstNote(ofTarget.repo, all)), draft)
    }
    else {
      pushBranch = pushBranchIn(null, now.branch, null)
      // What a press of Commit takes is what the list shows now, and each moved pointer that is still ticked.
      // With a path filter, only the uncommitted files that the list shows, and no pointer.
      val files = if (path != null) filteredSelection(ownFiles, changes) else j3.git.commitSelection(changes)
      selection = if (path != null || files.refusal != null || ownRead == null) files else files.copy(tracked = files.tracked + now.ownPointers.map { it.path }.filter { it !in pointersOffIn(choice, now.folder) })
      val area = commitAreaState(
        scope, scratch = false, selection, draft.message, draft.amend, amendRefusalFor(draft.amend, amendOf, null), turnRuns = now.running, branch = now.branch,
        state = commits.value[now.threadId] ?: j3.git.CommitState.Idle, pathLine = path?.let { pathCommitLine(it, selection.paths.size, now.branch, topName(now.folder)) },
      )
      showCommitArea(now.threadId, if (choosing && own != null) inRepository(area, own, j3.changes.choicesBesideOwn(own, now.others), now.repos, j3.changes.submoduleFirstNote(own, all)) else area, draft)
    }
    message.text = ""
    cards.show(center, LIST)
    revalidate()
    repaint()
    onFilled()
  }

  /**
   * Fills the window for a thread whose folder holds several repositories. Each repository with something to show has
   * a head, and its files are under it. The sums are in the line under the header. The commit area names the one
   * repository it acts on. Only what is uncommitted is listed: the other scopes are of one tree.
   */
  private fun renderSeveral(now: ThreadPanelState, several: List<j3.changes.RepoChanges>, choice: ChangesChoice, busy: Boolean) {
    // A review is of one repository's changes: a place of several has no Review.
    showReview(null, ChangeScope.UNCOMMITTED, null, 0)
    val files = several.flatMap { it.changes?.files.orEmpty() }
    val read = several.all { it.changes != null || it.notRead }
    val count = j3.changes.repoFileCount(several)
    val state = ChangesTabState(ChangeScope.UNCOMMITTED, files, "", choice.selected, if (read && count == 0) emptyChangesWords(ChangeScope.UNCOMMITTED, now.project, null) else choice.notice)
    this.state = state
    val whole = several.all { it.changes?.let { changes -> j3.changes.lineTotals(changes) != null } ?: !it.notRead } && files.isNotEmpty()
    // Read, and read well: a read that failed carries a problem and counts no file.
    val anyRead = several.any { repo -> repo.changes.let { it != null && it.problem == null } }
    showSummary(severalSummary(anyRead, count, if (whole) "+${files.sumOf { it.added }}" else null, if (whole) "−${files.sumOf { it.removed }}" else null), busy || !read)
    // With the filter on: the documents of the turn alone, in whichever repository they are.
    val shown = filter
    val listed = shown?.let { filterRepoChanges(several, now.folder, it) } ?: several
    if (shown != null && anyRead) showSummary(filteredSummary(listed.flatMap { it.changes?.files.orEmpty() }, count, whole, unit = shown !is ChangesFilter.Path), busy || !read)
    val pathUnread = (shown as? ChangesFilter.Path)?.let { pathNotRead(it, now.folder, several) } == true
    val said = if (pathUnread) WHY_CHANGES_FAILED else filteredNote(shown, listed.isEmpty(), filterEmptySaid(shown, files.isNotEmpty(), read), state.note, top = topName(now.folder))
    note.text = said.orEmpty()
    note.isVisible = said != null
    note.foreground = if (pathUnread) KitSwing.color(KitColor.Danger) else KitSwing.color(KitColor.InkMuted)
    val rows = repoRows(listed, now.repos, now.folder, grouped, choice.collapsed, now.viewed, choice.pointersOff)
    fill(rows, choice.selected)
    showViewed(rows.count { it is ChangeRow.File && it.viewed }, files.size)
    // The junk of every repository together, with the link that lists it. The lines for `.gitignore` are of one repository: that link is not drawn here.
    showJunk(j3.changes.ThreadChanges(emptyList(), null, junk = several.sumOf { it.changes?.junk ?: 0 }), choice.showJunk)
    junkIgnoreLink.isVisible = false
    showMerge(null)
    // The one repository a press of Commit acts on: the one that was picked, else that of the row the user stands on.
    val standing = (list.selectedValue as? ChangeRow.File)?.let { Path.of(now.folder, it.change.path).form() } ?: (list.selectedValue as? ChangeRow.Pointer)?.root
    val path = shown as? ChangesFilter.Path
    // With a path filter the commit acts in the repository that holds the path, on what the list shows of it.
    val target = if (path != null) repoOfPath(now.folder, path.path, several.map { it.repo.root })?.let { root -> several.firstOrNull { it.repo.root == root }?.repo }
    else j3.changes.commitTarget(several, standing, choice.commitIn)
    val ofTarget = several.firstOrNull { it.repo.root == target?.root }
    commitRoot = target?.root
    selection = when {
      ofTarget == null -> j3.git.CommitSelection(emptyList(), emptyList(), null)
      path != null -> filteredSelection(listed.firstOrNull { it.repo.root == ofTarget.repo.root }?.changes?.files.orEmpty(), ofTarget.changes)
      else -> j3.changes.repoSelection(ofTarget, pointersOffIn(choice, ofTarget.repo.root))
    }
    val draft = choices.commitDraftOf(now.threadId)
    // Push and amend act on the repository that is named. Merge needs a branch of the thread, which a thread in such a folder has not: no button.
    pushBranch = pushBranchIn(commitRoot ?: now.folder, now.branch, ofTarget?.branch)
    val area = commitAreaState(
      ChangeScope.UNCOMMITTED, scratch = false, selection, draft.message, draft.amend, amendRefusalFor(draft.amend, amends.value[now.threadId], commitRoot), turnRuns = now.running,
      branch = pushBranch, state = commits.value[now.threadId] ?: j3.git.CommitState.Idle, pathLine = path?.let { pathCommitLine(it, selection.paths.size, pushBranch, topName(now.folder)) },
    )
    showCommitArea(now.threadId, inRepository(area, target, j3.changes.commitChoices(several), now.repos, target?.let { j3.changes.submoduleFirstNote(it, several) }), draft)
    message.text = ""
    cards.show(center, LIST)
    revalidate()
    repaint()
    onFilled()
  }

  /** The pointers of the repository at [root] that are not ticked, each by its path in that repository. */
  private fun pointersOffIn(choice: ChangesChoice, root: String): Set<String> = choice.pointersOff.filter { it.startsWith("$root/") }.mapTo(HashSet()) { it.removePrefix("$root/") }

  /** Puts [wanted] into the list. The row the user stands on stays picked; else the row of the [selected] file is ([pickedRow]). */
  private fun fill(wanted: List<ChangeRow>, selected: String?) {
    filling = true
    try {
      // Another thread, or another file asked for: the group the user stood on gives way.
      val place = thread?.threadId to selected
      val navigated = place != filledFor
      filledFor = place
      if (rows.items != wanted) rows.replaceAll(wanted)
      val at = pickedRow(wanted, list.selectedValue, selected, navigated)
      if (at < 0) list.clearSelection() else if (list.selectedIndex != at) list.selectedIndex = at
    }
    finally {
      filling = false
    }
  }

  /** Opens the file at [path] itself in the editor area, to be read as every file is: the selected file when none is given. */
  private fun openInEditor(path: String? = state?.selected) {
    val now = thread ?: return
    if (path == null) return
    scope.launch {
      val opened = openInEditor(project, now.folder, path, owner = j3.ui.files.Owner(now.threadId, now.projectPath, now.folder)) { thread?.threadId == now.threadId && thread?.folder == now.folder }
      if (!opened && thread?.threadId == now.threadId) say("$path cannot be opened: it is gone, or it is not inside the thread's folder.")
    }
  }

  private companion object {
    const val MESSAGE = "message"
    const val LIST = "list"
    const val READING = "reading"
    const val ROW_MENU = "j3.Changes.RowMenu"
  }
}

private fun changesInset(bottom: Int) =
  JBUI.Borders.compound(horizontalInset(KitSpace.s3), JBUI.Borders.emptyBottom(bottom))

private fun horizontalInset(space: Int) = JBUI.Borders.compound(JBUI.Borders.emptyLeft(space), JBUI.Borders.emptyRight(space))

/** The file of [row] in [folder] as a drag takes it; null for a row of no file and for a file that is deleted. */
internal fun changedFile(folder: String, row: ChangeRow?): java.nio.file.Path? =
  (row as? ChangeRow.File)?.change?.takeIf { it.kind != j3.changes.ChangeKind.DELETED }?.let { java.nio.file.Path.of(folder, it.path) }
