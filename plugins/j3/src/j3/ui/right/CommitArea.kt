package j3.ui.right

import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.util.SystemInfo
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import j3.ui.J3Colors
import j3.ui.diff.OutlineButton
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.Box
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.event.DocumentEvent

/** What the commit area asks of the window around it. */
internal class CommitAreaActions(
  /** The user pressed `Commit`, or `Commit and Push…` when [andPush] is true. */
  val commit: (andPush: Boolean) -> Unit,
  /** The user pressed Stop while a commit runs. */
  val stop: () -> Unit,
  /** The user typed in the message box, or ticked or unticked Amend in the More menu. */
  val drafted: (CommitDraft) -> Unit,
  /** The user chose the repository to commit in, by its root. */
  val pickRepository: (root: String) -> Unit = {},
  /** The user pressed `Generate`: the thread's agent is asked once for a message. */
  val generate: () -> Unit = {},
  /** The user pressed `Use it` on a generated message offered beside the box: it takes the box's place. */
  val useGenerated: () -> Unit = {},
  /** The user pressed `Dismiss` on a generated message offered beside the box. */
  val dismissGenerated: () -> Unit = {},
)

/**
 * Whether the row of the commit box wraps. [generate] and [buttons] are their widths. [gap] is the space between
 * them. [room] is the width of the row. It wraps when they do not fit side by side.
 */
fun commitRowWraps(generate: Int, buttons: Int, gap: Int, room: Int): Boolean = generate + gap + buttons > room

/**
 * The layout of the row under the message of the commit box. Its children are Generate and then the commit buttons,
 * in that order, which is also the order of Tab. A child that is not on show takes no room.
 * Side by side, Generate is at the left and the buttons at the right.
 * When [commitRowWraps] says so, Generate has a row of its own. The buttons are under it, at the right, and each
 * goes on a row of its own when the two do not fit in one. The height is the height of these rows. The width of the
 * container decides, so a container with no width yet is one row.
 */
internal class CommitRowLayout(private val gap: Int, private val rowGap: Int, private val buttonGap: Int = gap) : java.awt.LayoutManager {
  override fun addLayoutComponent(name: String?, comp: java.awt.Component?) {}
  override fun removeLayoutComponent(comp: java.awt.Component?) {}

  /**
   * Where each child on show goes, as bounds in a container of [room] width with its top left at 0. The size of all
   * of them together comes with it. [children] are the children on show. The first is Generate when [hasGenerate] says so.
   */
  private fun place(children: List<java.awt.Component>, hasGenerate: Boolean, room: Int): Pair<List<java.awt.Rectangle>, java.awt.Dimension> {
    val sizes = children.map { it.preferredSize }
    val generate = if (hasGenerate) sizes[0] else java.awt.Dimension()
    val buttons = if (hasGenerate) sizes.drop(1) else sizes
    val buttonsWidth = buttons.sumOf { it.width } + buttonGap * (buttons.size - 1).coerceAtLeast(0)
    val buttonsHeight = buttons.maxOfOrNull { it.height } ?: 0
    val between = if (hasGenerate && buttons.isNotEmpty()) gap else 0
    if (room <= 0 || !hasGenerate || buttons.isEmpty() || !commitRowWraps(generate.width, buttonsWidth, gap, room)) {
      val height = maxOf(generate.height, buttonsHeight)
      val bounds = ArrayList<java.awt.Rectangle>()
      if (hasGenerate) bounds += java.awt.Rectangle(0, (height - generate.height) / 2, generate.width, generate.height)
      var x = (if (room > 0) room else generate.width + between + buttonsWidth) - buttonsWidth
      for (size in buttons) {
        bounds += java.awt.Rectangle(x, (height - size.height) / 2, size.width, size.height)
        x += size.width + buttonGap
      }
      return bounds to java.awt.Dimension(generate.width + between + buttonsWidth, height)
    }
    val bounds = ArrayList<java.awt.Rectangle>()
    bounds += java.awt.Rectangle(0, 0, minOf(generate.width, room), generate.height)
    var y = generate.height + rowGap
    var width = generate.width
    val together = buttonsWidth <= room
    if (together) {
      var x = room - buttonsWidth
      for (size in buttons) {
        bounds += java.awt.Rectangle(x, y + (buttonsHeight - size.height) / 2, size.width, size.height)
        x += size.width + buttonGap
      }
      y += buttonsHeight
      width = maxOf(width, buttonsWidth)
    }
    else {
      // One button to a row, each at the right, each as wide as it is or as the room is.
      for ((at, size) in buttons.withIndex()) {
        val w = minOf(size.width, room)
        bounds += java.awt.Rectangle(room - w, y, w, size.height)
        y += size.height + if (at < buttons.size - 1) rowGap else 0
        width = maxOf(width, w)
      }
    }
    return bounds to java.awt.Dimension(width, y)
  }

  private fun roomOf(parent: java.awt.Container): Int = parent.width - parent.insets.left - parent.insets.right

  override fun preferredLayoutSize(parent: java.awt.Container): java.awt.Dimension {
    val shown = parent.components.filter { it.isVisible }
    if (shown.isEmpty()) return java.awt.Dimension()
    val size = place(shown, parent.componentCount > 0 && parent.getComponent(0).isVisible, roomOf(parent)).second
    val inset = parent.insets
    return java.awt.Dimension(size.width + inset.left + inset.right, size.height + inset.top + inset.bottom)
  }

  override fun minimumLayoutSize(parent: java.awt.Container): java.awt.Dimension = preferredLayoutSize(parent)

  /** The height of the last layout: the height the parent asked for was for another width when this changes. */
  private var laidHeight = -1

  override fun layoutContainer(parent: java.awt.Container) {
    // A child that is not on show takes no room and no row: a hidden button leaves no gap.
    val children = parent.components.filter { it.isVisible }
    if (children.isEmpty()) return
    val (bounds, size) = place(children, parent.getComponent(0).isVisible, roomOf(parent))
    val inset = parent.insets
    for ((child, at) in children.zip(bounds)) child.setBounds(inset.left + at.x, inset.top + at.y, at.width, at.height)
    if (size.height != laidHeight) {
      laidHeight = size.height
      javax.swing.SwingUtilities.invokeLater { parent.revalidate() }
    }
  }
}

/**
 * An action with a key that holds only while the focus is inside one window of j3.
 * The key is registered on the component of that window.
 * The keymap keeps the key for its own action everywhere else.
 */
internal abstract class WindowKeyAction : DumbAwareAction()

/**
 * The commit area at the bottom of Changes, as the board `Main` draws it. It is one rounded box with the message
 * (the placeholder `Commit message`, two to eight rows) and a row under it. In the row `Generate` stands at the left,
 * and `Commit` and `Commit and Push…` at the right. Amend is in the More menu: while it is on, `Commit` reads
 * `Amend commit`. Under the box one line says where the commit is. The area only draws. What it shows comes from [show].
 * What the user does goes to [actions].
 * Made and used on the UI thread.
 */
internal class CommitArea(private val actions: CommitAreaActions) : JPanel(VerticalLayout(JBUI.scale(8))) {
  /** `Commit in: backend`, in a place of several repositories: a choice when there is more than one to commit in. */
  private val repository = j3.ui.windows.HeaderChoice { under -> chooseRepository(under) }.apply { toolTipText = "The one repository that Commit acts on" }
  private val repositoryWords = JBLabel().apply { foreground = J3Colors.soft; font = JBUI.Fonts.smallFont() }

  /** What to commit first: a submodule of the repository has changes of its own. */
  private val before = plainText().apply { font = JBUI.Fonts.smallFont(); foreground = J3Colors.dim }
  private val repositoryRow = JPanel(VerticalLayout(JBUI.scale(4))).apply {
    isOpaque = false
    add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { isOpaque = false; add(repository); add(repositoryWords) })
    add(before)
    isVisible = false
  }

  private fun chooseRepository(under: JComponent) {
    val offered = state?.repositories.orEmpty()
    if (offered.isEmpty()) return
    val group = com.intellij.openapi.actionSystem.DefaultActionGroup()
    for ((root, name) in offered) group.add(object : DumbAwareAction(name) {
      override fun actionPerformed(e: AnActionEvent) = actions.pickRepository(root)
    })
    val context = com.intellij.ide.DataManager.getInstance().getDataContext(under)
    j3.ui.selectPopup(null, group, context).showUnderneathOf(under)
  }
  /** `Generate`: quiet text at the left of the row under the message. */
  private val generateButton = OutlineButton("Generate", small = true, bare = true).apply {
    standsOn = J3Colors.window
    border = JBUI.Borders.empty(4, 0, 4, 8)
    bareInk = J3Colors.boxDim
    addActionListener { actions.generate() }
  }

  /** The line under the box while Generate runs, or why it gave no message. */
  private val generateLine = plainText().apply { font = JBUI.Fonts.smallFont(); isVisible = false }

  /** A generated message offered beside what the user typed: `Generated`, the text, `Use it` and `Dismiss`, in a dashed frame. */
  private val offeredText = plainText()
  private val offer = JPanel(VerticalLayout(JBUI.scale(6))).apply {
    isOpaque = false
    border = javax.swing.BorderFactory.createCompoundBorder(
      javax.swing.BorderFactory.createDashedBorder(J3Colors.line, 1f, 4f, 3f, true), JBUI.Borders.empty(6, 8),
    )
    add(JBLabel("Generated").apply { foreground = J3Colors.dim; font = JBUI.Fonts.smallFont() })
    add(offeredText)
    add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
      isOpaque = false
      add(OutlineButton("Use it", small = true).apply { border = JBUI.Borders.empty(2, 10); addActionListener { actions.useGenerated() } })
      add(Box.createHorizontalStrut(JBUI.scale(8)))
      add(OutlineButton("Dismiss", small = true).apply { border = JBUI.Borders.empty(2, 10); addActionListener { actions.dismissGenerated() } })
    })
    isVisible = false
  }

  private val message = JBTextArea().apply {
    lineWrap = true
    wrapStyleWord = true
    font = UIUtil.getLabelFont()
    background = J3Colors.window
    // The room around the text is of the box, not of the text: a line never shows in it.
    border = JBUI.Borders.empty()
    accessibleContext.accessibleName = "Commit message"
    emptyText.appendText("Commit message", SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, J3Colors.boxDim))
  }

  /** The height of one row of the message. */
  private fun rowHeight(): Int = message.getFontMetrics(message.font).height

  /** Shows whole rows only: two, more with the text, eight at most ([messageRows]). A longer text scrolls. */
  private val messageScroll = object : JBScrollPane(message) {
    init {
      border = JBUI.Borders.empty()
      isOpaque = false
      viewport.isOpaque = false
      horizontalScrollBarPolicy = HORIZONTAL_SCROLLBAR_NEVER
    }

    override fun getPreferredSize(): java.awt.Dimension {
      val row = rowHeight()
      val lines = (message.preferredSize.height + row - 1) / row
      return java.awt.Dimension(super.getPreferredSize().width, messageRows(lines) * row)
    }
  }

  /** Whether Amend is on. The More menu of Changes ticks it ([tickAmend]); the draft says it again at each [show]. */
  private var amendOn = false

  /** Whether Amend can be ticked now: not while the area is hidden or a commit runs. */
  private var amendAllowed = false
  private val commitButton = OutlineButton(commitLabel(false)).apply { standsOn = J3Colors.window; border = JBUI.Borders.empty(4, 12); addActionListener { actions.commit(false) } }
  private val pushButton = OutlineButton("Commit and Push…", inverse = true).apply { standsOn = J3Colors.window; border = JBUI.Borders.empty(4, 12); addActionListener { actions.commit(true) } }
  private val note = plainText().apply { font = JBUI.Fonts.smallFont() }
  private val stop = ActionLink("Stop") { actions.stop() }.apply { font = JBUI.Fonts.smallFont(); toolTipText = "Stop the commit. Nothing is committed" }

  /** True while the controls are filled from the state: a change made then is not the user's. */
  private var filling = false
  private var state: CommitAreaState? = null

  /** The keys of the two buttons. They hold while the focus is in the window that [registerKeys] names. */
  private val commitKey = KeyStroke.getKeyStroke(KeyEvent.VK_K, if (SystemInfo.isMac) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK)
  private val pushKey = KeyStroke.getKeyStroke(KeyEvent.VK_K, (if (SystemInfo.isMac) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK) or InputEvent.ALT_DOWN_MASK)

  init {
    isOpaque = false
    border = JBUI.Borders.empty(0)
    add(repositoryRow)
    add(object : JPanel(BorderLayout(0, JBUI.scale(8))) {
      init {
        isOpaque = false
        // One pixel for the line. Then 10 px above, 12 at the left, 10 at the right and 8 below, as the board has them.
        border = JBUI.Borders.empty(11, 13, 9, 11)
        add(messageScroll, BorderLayout.CENTER)
        // `Generate` at the left, the two commit buttons at the right, 6 px apart.
        // When the box is too narrow for all three, Generate goes on a row above the two commit buttons.
        add(JPanel(CommitRowLayout(JBUI.scale(8), JBUI.scale(4), JBUI.scale(6))).apply {
          isOpaque = false
          add(generateButton)
          add(commitButton)
          add(pushButton)
        }, BorderLayout.SOUTH)
      }

      override fun paintComponent(g: java.awt.Graphics) {
        val g2 = g.create() as java.awt.Graphics2D
        try {
          g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
          g2.setRenderingHint(java.awt.RenderingHints.KEY_STROKE_CONTROL, java.awt.RenderingHints.VALUE_STROKE_PURE)
          val arc = JBUI.scale(12) * 2f
          // Half a pixel inside the bounds: each of the four edges is one whole pixel of the line colour.
          val box = java.awt.geom.RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, arc, arc)
          g2.color = J3Colors.window
          g2.fill(box)
          g2.color = if (message.isFocusOwner) J3Colors.focus else J3Colors.strongLine
          g2.draw(box)
        }
        finally {
          g2.dispose()
        }
      }
    })
    add(generateLine)
    add(offer)
    add(JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
      isOpaque = false
      add(note, BorderLayout.CENTER)
      add(JPanel(FlowLayout(FlowLayout.RIGHT, 0, 0)).apply { isOpaque = false; add(stop) }, BorderLayout.EAST)
    })
    message.document.addDocumentListener(object : DocumentAdapter() {
      override fun textChanged(e: DocumentEvent) {
        if (!filling) actions.drafted(CommitDraft(message.text, amendOn))
        // The box grows and shrinks with the text. The scroll pane ends a validation: the area itself is laid out again.
        messageScroll.revalidate()
        this@CommitArea.revalidate()
      }
    })
    // A text wraps into other rows at another width: the height is worked out again for the width the box has now.
    message.addComponentListener(object : java.awt.event.ComponentAdapter() {
      private var width = -1
      override fun componentResized(e: java.awt.event.ComponentEvent) {
        if (message.width == width) return
        width = message.width
        messageScroll.revalidate()
        this@CommitArea.revalidate()
      }
    })
    message.addFocusListener(object : java.awt.event.FocusAdapter() {
      override fun focusGained(e: java.awt.event.FocusEvent) = repaint()
      override fun focusLost(e: java.awt.event.FocusEvent) = repaint()
    })
    note.isVisible = false
    stop.isVisible = false
  }

  /**
   * Gives the two commit buttons their keys for as long as the focus is inside [window]. A key runs what a press
   * of its button runs, and nothing when the button cannot be pressed.
   */
  fun registerKeys(window: JComponent) {
    fun key(stroke: KeyStroke, andPush: Boolean) = object : WindowKeyAction() {
      override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.EDT
      override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = isShowing && state?.commit == true && (!andPush || state?.pushShown == true)
      }

      override fun actionPerformed(e: AnActionEvent) {
        if (isShowing && state?.commit == true && (!andPush || state?.pushShown == true)) actions.commit(andPush)
      }
    }.registerCustomShortcutSet(CustomShortcutSet(stroke), window)
    key(commitKey, andPush = false)
    key(pushKey, andPush = true)
  }

  /** Draws [state] with what the user typed and ticked in [draft]. The box is filled only when it says something else. */
  fun show(state: CommitAreaState, draft: CommitDraft, generate: GenerateView = GenerateView(), files: Int = 0, agentReady: Boolean = true) {
    this.state = state
    val button = j3.git.generateButton(generate.state, files, draft.amend, agentReady)
    generateButton.text = button.label
    generateButton.isEnabled = button.enabled && !state.running
    generateButton.toolTipText = button.tooltip
    when (val now = generate.state) {
      is j3.git.GenerateState.Running -> {
        generateLine.text = generatingNote(generate.agent, generate.files)
        generateLine.foreground = J3Colors.dim
      }
      is j3.git.GenerateState.Failed -> {
        generateLine.text = j3.git.generateFailure(now.reason)
        generateLine.foreground = J3Colors.red
      }
      else -> generateLine.text = ""
    }
    generateLine.isVisible = generateLine.text.isNotEmpty()
    val offered = (generate.state as? j3.git.GenerateState.Offered)?.text
    // Drawn with each line cut as j3 shows a line; `Use it` takes the message whole.
    offeredText.text = offered?.lines()?.joinToString("\n") { j3.git.shownLine(it) }.orEmpty()
    offer.isVisible = offered != null
    filling = true
    try {
      isVisible = state.shown
      if (message.text != draft.message) {
        message.text = draft.message
        // A message that was not typed here is shown from its first line.
        message.caretPosition = 0
      }
      repositoryRow.isVisible = state.commitIn != null
      // A choice when there is one to make, and plain words when there is none.
      repository.isVisible = state.repositories.isNotEmpty()
      repository.text = state.commitIn.orEmpty()
      repositoryWords.isVisible = state.repositories.isEmpty()
      repositoryWords.text = state.commitIn.orEmpty()
      before.text = state.before.orEmpty()
      before.isVisible = state.before != null
      amendOn = draft.amend
      amendAllowed = state.amend
      commitButton.text = commitLabel(draft.amend)
      message.isEditable = !state.running
      commitButton.isEnabled = state.commit
      pushButton.isEnabled = state.commit
      pushButton.isVisible = state.pushShown
      val (commitTip, pushTip) = commitTooltips(state, KeymapUtil.getKeystrokeText(commitKey), KeymapUtil.getKeystrokeText(pushKey), draft.amend)
      commitButton.toolTipText = commitTip
      pushButton.toolTipText = pushTip
      note.text = state.note.orEmpty()
      note.isVisible = state.note != null
      note.foreground = if (state.problem) J3Colors.red else J3Colors.dim
      stop.isVisible = state.running
    }
    finally {
      filling = false
    }
    revalidate()
    repaint()
  }

  /** Puts the focus in the message box, with the caret at the end of the draft (Commit File…, issue #46). On the UI thread. */
  fun focusMessage() {
    message.caretPosition = message.document.length
    message.requestFocusInWindow()
  }

  /** For the dev commands: types [text] into the box, as the keyboard does. */
  fun type(text: String) {
    message.text = text
    message.caretPosition = 0
  }

  /** For the dev commands: presses `Generate` when it can be pressed. */
  fun pressGenerate(): Boolean {
    if (!generateButton.isVisible || !generateButton.isEnabled) return false
    generateButton.doClick()
    return true
  }

  /** Whether Amend is on. */
  fun amendTicked(): Boolean = amendOn

  /** Whether Amend can be ticked now: not while the area is hidden or a commit runs. */
  fun amendEnabled(): Boolean = amendAllowed

  /** Turns Amend on or off, as the More menu and the dev commands do, where Amend can be ticked. The draft goes to the window, and `Commit` changes its words. */
  fun tickAmend(on: Boolean) {
    if (amendAfter(amendAllowed, amendOn, on) == amendOn) return
    amendOn = on
    commitButton.text = commitLabel(on)
    actions.drafted(CommitDraft(message.text, on))
  }

  /** For the dev commands: presses `Commit`, or `Commit and Push…`, when the button can be pressed. */
  fun press(andPush: Boolean): Boolean {
    val button = if (andPush) pushButton else commitButton
    if (!button.isVisible || !button.isEnabled) return false
    button.doClick()
    return true
  }

  /** A line for whoever checks the area without looking at it. */
  fun describe(): String = if (!isVisible) "hidden" else
    (state?.commitIn?.let { "in='$it' choices=${state?.repositories?.map { choice -> choice.second }} before='${state?.before.orEmpty()}' " }.orEmpty()) +
    "message='${message.text.lines().firstOrNull().orEmpty()}' rows=${messageScroll.height / rowHeight().coerceAtLeast(1)} amend=$amendOn${if (amendAllowed) "" else " (off)"} " +
    "commit=${if (commitButton.isEnabled) "on" else "off"} '${commitButton.toolTipText}' " +
    "push=${if (!pushButton.isVisible) "none" else if (pushButton.isEnabled) "on" else "off"} '${pushButton.toolTipText}' " +
    "note='${note.text}'${if (stop.isVisible) " [Stop]" else ""} " +
    "generate=${if (generateButton.isEnabled) "on" else "off"} '${generateButton.text}' tip='${generateButton.toolTipText}' line='${generateLine.text}' offered='${offeredText.text.lines().firstOrNull().orEmpty()}'"
}
