package j3.ui.windows

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.impl.content.ToolWindowContentUi
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import j3.ui.J3Colors
import j3.ui.right.ChangeScope
import j3.ui.right.ScopeMenu
import j3.ui.right.scopeLabel
import java.awt.Cursor
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.SwingConstants

/** The boards draw the icons of a header always, not only under the pointer. */
internal fun keepHeaderIcons(toolWindow: ToolWindow) {
  toolWindow.component.putClientProperty(ToolWindowContentUi.DONT_HIDE_TOOLBAR_IN_HEADER, true)
}

/**
 * How a closed select is drawn in [seen] pixels: its label [text], and where its chevron stands, [iconX]. The chevron
 * is whole and inside [seen] always. The label is cut at its end between whole characters, with a `…`. The select is
 * [tight] when its label does not fit whole.
 */
data class SelectFit(val text: String, val iconX: Int, val tight: Boolean)

/**
 * The look of a select that has [seen] pixels. It has [left] and [right] of border, and [gap] before a chevron that
 * is [iconWidth] wide. [measure] gives the width of a text.
 */
fun selectFit(label: String, seen: Int, left: Int, right: Int, gap: Int, iconWidth: Int, measure: (String) -> Int): SelectFit {
  val room = seen - left - right - gap - iconWidth
  val text = if (measure(label) <= room) label else j3.ui.right.cutEnd(label) { measure(it) <= room }
  val iconX = minOf(left + measure(text) + (if (text.isEmpty()) 0 else gap), seen - iconWidth).coerceAtLeast(0)
  return SelectFit(text, iconX, tight = text != label)
}

/**
 * A choice in a header whose list does not fit as tabs or is not fixed ([j3.ui.choiceControl]): its value as small
 * text and a chevron, with no outline; the list opens under it. A click runs [onClick].
 */
internal class HeaderChoice(private val onClick: (JComponent) -> Unit) : JBLabel() {
  /** One choice is no choice: plain words, no chevron, nothing to open and nothing for the keyboard. */
  var plain: Boolean = false
    set(value) {
      if (field == value) return
      field = value
      icon = if (value) null else AllIcons.General.ChevronDown
      isFocusable = !value
      cursor = if (value) Cursor.getDefaultCursor() else Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
      revalidate()
      repaint()
    }

  /** What the select is told when [tight] changes: the totals beside it give way first. */
  var onTight: (Boolean) -> Unit = {}

  /** The width that something beside the select took before it gave way, 0 while it shows. The row is tight by the room it would have with it. */
  var givenBack: () -> Int = { 0 }

  /** Whether the header row is too narrow for the select whole, with what is beside it shown. */
  var tight: Boolean = false
    private set

  /** The width of the select that can be seen: a toolbar that is too narrow for it cuts it at its end. */
  private fun seenWidth(): Int = if (parent == null) width else visibleRect.width.takeIf { it > 0 } ?: width

  /** How the select is drawn now, for the room it has. */
  internal fun fitNow(): SelectFit {
    val chevron = icon
    return selectFit(text.orEmpty(), seenWidth(), insets.left, insets.right, iconTextGap, chevron?.iconWidth ?: 0, getFontMetrics(font)::stringWidth)
  }

  /** The header row the select lies in: the nearest ancestor laid out as a border layout with a part at its east. */
  private fun row(): java.awt.Container? {
    var up: java.awt.Container? = parent
    while (up != null) {
      val layout = up.layout
      if (layout is java.awt.BorderLayout && layout.getLayoutComponent(java.awt.BorderLayout.EAST) != null) return up
      up = up.parent
    }
    return null
  }

  /**
   * The pixels the header row has left when its middle and its east take the width they ask for. Under 0 the middle,
   * and the select in it, is cut by that much. Null while the row has no width yet. The widths of the select and its
   * parents say nothing of this. A toolbar gives a select the width it asks for, and the row makes the cut.
   */
  internal fun spare(): Int? {
    val row = row() ?: return null
    if (row.width <= 0) return null
    val layout = row.layout as java.awt.BorderLayout
    var used = row.insets.left + row.insets.right
    var parts = 0
    for (place in listOf(java.awt.BorderLayout.CENTER, java.awt.BorderLayout.EAST, java.awt.BorderLayout.WEST)) {
      val part = layout.getLayoutComponent(place) ?: continue
      if (!part.isVisible) continue
      used += part.preferredSize.width
      parts++
    }
    return row.width - used - layout.hgap * (parts - 1).coerceAtLeast(0)
  }

  /** Looks at the room again; says it to [onTight] when it changed. */
  fun refit() {
    if (plain) return
    val spare = spare() ?: return
    // With what was given back shown again, the row would have that much less.
    val now = spare - givenBack() < 0
    if (now != tight) {
      tight = now
      onTight(now)
    }
  }

  private var watched: java.awt.Container? = null
  private val rowWatch = object : java.awt.event.ComponentAdapter() {
    override fun componentResized(e: java.awt.event.ComponentEvent) = refit()
  }

  override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
    super.setBounds(x, y, width, height)
    refit()
  }

  override fun addNotify() {
    super.addNotify()
    // A row that is made wider gives the select no more width than it asks for: the row is watched too.
    watched = row()?.also { it.addComponentListener(rowWatch) }
    refit()
  }

  override fun removeNotify() {
    watched?.removeComponentListener(rowWatch)
    watched = null
    super.removeNotify()
  }

  init {
    icon = AllIcons.General.ChevronDown
    // A toolbar that is narrower than the select does not resize it: its parts are cut. Its width is looked at again then.
    addHierarchyBoundsListener(object : java.awt.event.HierarchyBoundsAdapter() {
      override fun ancestorResized(e: java.awt.event.HierarchyEvent) {
        refit()
        repaint()
      }
    })
    horizontalTextPosition = SwingConstants.LEFT
    iconTextGap = JBUI.scale(4)
    font = JBUI.Fonts.smallFont()
    border = JBUI.Borders.empty(1, 8)
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    // As a closed select is: reached with Tab, and every key of a closed select opens the list ([j3.ui.closedKey]).
    isFocusable = true
    for (code in listOf(java.awt.event.KeyEvent.VK_SPACE, java.awt.event.KeyEvent.VK_ENTER, java.awt.event.KeyEvent.VK_DOWN, java.awt.event.KeyEvent.VK_UP,
                        java.awt.event.KeyEvent.VK_HOME, java.awt.event.KeyEvent.VK_END)) {
      val key = j3.ui.closedKey(code) ?: continue
      registerKeyboardAction({ open(j3.ui.OpenHow(key, null)) }, javax.swing.KeyStroke.getKeyStroke(code, 0), WHEN_FOCUSED)
    }
    // A letter typed opens the list at the row that begins with it.
    addKeyListener(object : java.awt.event.KeyAdapter() {
      override fun keyTyped(e: java.awt.event.KeyEvent) {
        if (e.isControlDown || e.isMetaDown || e.isAltDown || !Character.isLetterOrDigit(e.keyChar)) return
        open(j3.ui.OpenHow(j3.ui.ClosedKey.OPEN, e.keyChar))
        e.consume()
      }
    })
    addFocusListener(object : java.awt.event.FocusAdapter() {
      override fun focusGained(e: java.awt.event.FocusEvent) = repaint()
      override fun focusLost(e: java.awt.event.FocusEvent) = repaint()
    })
    addMouseListener(object : MouseAdapter() {
      override fun mousePressed(e: MouseEvent) {
        if (isEnabled && !plain) onClick(this@HeaderChoice)
      }
    })
  }

  /** Opens the list as [how] asks: the list that [onClick] makes takes it, and nothing of it is left for another list. */
  private fun open(how: j3.ui.OpenHow) {
    if (!isEnabled || plain) return
    j3.ui.NextOpening.next = how
    try {
      onClick(this)
    }
    finally {
      j3.ui.NextOpening.take()
    }
  }

  /**
   * The width of its words, the gap and the chevron, with the border, worked out at each call. It is never less,
   * so a width kept from an earlier text cannot cut the chevron.
   */
  override fun getPreferredSize(): java.awt.Dimension {
    val size = super.getPreferredSize()
    val words = text.orEmpty()
    val chevron = icon
    var width = insets.left + insets.right + getFontMetrics(font).stringWidth(words)
    if (chevron != null) width += chevron.iconWidth + if (words.isEmpty()) 0 else iconTextGap
    return java.awt.Dimension(maxOf(size.width, width), size.height)
  }

  override fun getMinimumSize(): java.awt.Dimension = preferredSize

  override fun paintComponent(g: Graphics) {
    // No outline of its own: only the keyboard draws one, round the words it is on.
    if (isFocusOwner) {
      val g2 = g.create() as Graphics2D
      try {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = JBUI.CurrentTheme.Focus.focusColor()
        val arc = JBUI.scale(6) * 2
        g2.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
      }
      finally {
        g2.dispose()
      }
    }
    val chevron = icon
    if (plain || chevron == null) return super.paintComponent(g)
    // The label is cut with `…` and the chevron stays whole inside what can be seen.
    val fit = fitNow()
    val g2 = g.create() as Graphics2D
    try {
      com.intellij.util.ui.GraphicsUtil.setupAAPainting(g2)
      g2.font = font
      g2.color = if (isEnabled) foreground else com.intellij.util.ui.UIUtil.getLabelDisabledForeground()
      val metrics = g2.fontMetrics
      val box = insets
      g2.drawString(fit.text, box.left, box.top + (height - box.top - box.bottom - metrics.height) / 2 + metrics.ascent)
      (if (isEnabled) chevron else com.intellij.openapi.util.IconLoader.getDisabledIcon(chevron)).paintIcon(this, g2, fit.iconX, (height - chevron.iconHeight) / 2)
    }
    finally {
      g2.dispose()
    }
  }
}

/**
 * The scopes of a header, as [j3.ui.choiceControl] says for them: tabs with every scope on show while they fit, the
 * select ([HeaderChoice]) when they do not, plain words for one scope. [control] says which, for the tabs' [words].
 */
internal class HeaderScopes(
  private val onPick: (Int) -> Unit, onOpen: (JComponent) -> Unit,
  /** What the totals beside the select say: it says it when they are hidden. */
  private val hidden: () -> String? = { null },
) : javax.swing.JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, 0)) {
  val tabs = j3.ui.J3Tabs { onPick(it) }
  val choice = HeaderChoice(onOpen)

  init {
    isOpaque = false
    border = JBUI.Borders.emptyLeft(4)
    add(tabs)
    add(choice)
    tabs.isVisible = false
  }

  /** The border and the parts on show side by side, worked out at each call: a width kept from an earlier look cannot cut the select. */
  override fun getPreferredSize(): java.awt.Dimension {
    val parts = components.filter { it.isVisible }.map { it.preferredSize }
    val inset = insets
    return java.awt.Dimension(inset.left + inset.right + parts.sumOf { it.width }, inset.top + inset.bottom + (parts.maxOfOrNull { it.height } ?: 0))
  }

  override fun getMinimumSize(): java.awt.Dimension = preferredSize

  /** Says the scopes: as tabs the [words] with the one at [picked], as a select the [label]. On the UI thread. */
  fun show(words: List<j3.ui.TabWord>, picked: Int, label: String, control: j3.ui.Control, tip: String) {
    tabs.show(words.map { it.copy(tip = it.tip ?: tip) }, picked)
    if (choice.text != label) choice.text = label
    // The totals give way when the select is tight: their words are then said by the select.
    val said = if (choice.tight) listOfNotNull(tip, hidden()).joinToString(". ") else tip
    choice.toolTipText = said
    choice.accessibleContext.accessibleDescription = said
    choice.plain = control == j3.ui.Control.TEXT
    val asTabs = control == j3.ui.Control.TABS
    if (tabs.isVisible != asTabs || choice.isVisible == asTabs) {
      tabs.isVisible = asTabs
      choice.isVisible = !asTabs
    }
    revalidate()
    repaint()
  }

  /** For a dev run: what is drawn, in counts. No label: the one of the branch scope names a branch. */
  fun said(): String = if (tabs.isVisible) "tabs=${tabs.said().size} picked=${tabs.picked}" else if (choice.plain) "text" else "select"
}

/**
 * The scope of Changes beside the window's title: tabs with every scope on show while they fit there, else a select
 * that says the scope and lists the others under it ([HeaderScopes]). [control] says which for the width the window has.
 */
internal class ScopeAction(
  private val menu: () -> ScopeMenu?, private val shown: () -> ChangeScope?, private val pick: (ChangeScope) -> Unit,
  /** What the scopes say under the pointer. */
  private val tip: () -> String = { "Which changes are listed" },
  private val control: () -> j3.ui.Control = { j3.ui.Control.SELECT },
) : DumbAwareAction(), CustomComponentAction {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  /** Told when the select has too little room, and when it has enough again: the totals hide and show. */
  var onTight: (Boolean) -> Unit = {}

  /** The width the totals gave back by hiding; 0 while they show. */
  var givenBack: () -> Int = { 0 }

  /** What the totals say, for the select to say while they are hidden. */
  var totalsSaid: () -> String? = { null }

  override fun update(e: AnActionEvent) {
    val now = menu()
    // A thread with no repository has no scopes, and neither has no thread.
    e.presentation.isEnabledAndVisible = now != null
    e.presentation.text = now?.label.orEmpty()
    e.presentation.description = tip()
  }

  override fun actionPerformed(e: AnActionEvent) {}

  /** The components that were made for this action. One that is gone is forgotten. */
  private val made = java.util.Collections.newSetFromMap(java.util.WeakHashMap<HeaderScopes, Boolean>())

  /**
   * Says the scope of the list in every header now. The toolbar asks [update] only now and then: a header that
   * waited for it said the scope of the list before.
   */
  fun refresh() {
    for (scopes in made) fill(scopes)
  }

  private fun fill(scopes: HeaderScopes) {
    val now = menu()
    scopes.isVisible = now != null
    if (now == null) return
    scopes.show(now.entries.map { j3.ui.TabWord(scopeLabel(it, now.base)) }, now.entries.indexOf(shown()), now.label, control(), tip())
  }

  /** For a dev run: what each header of this action draws. */
  fun said(): List<String> = made.filter { it.isShowing }.map { it.said() }

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent = HeaderScopes(
    hidden = { totalsSaid() },
    // Every press asks for its scope: the pick of the list as it is drawn may be another that is on its way.
    onPick = { at -> menu()?.entries?.getOrNull(at)?.let(pick) },
    onOpen = { component ->
      val now = menu() ?: return@HeaderScopes
      val group = DefaultActionGroup()
      for (scope in now.entries) group.add(object : DumbAwareToggleAction(scopeLabel(scope, now.base)) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun isSelected(e: AnActionEvent) = shown() == scope
        override fun setSelected(e: AnActionEvent, state: Boolean) {
          // Every press asks for its scope, also a press on the entry that is ticked: the tick is of the list as it
          // is drawn, and a pick that is on its way may be another.
          pick(scope)
        }
      })
      val context = com.intellij.ide.DataManager.getInstance().getDataContext(component)
      j3.ui.selectPopup(null, group, context).showUnderneathOf(component)
    },
  ).also {
    made += it
    it.choice.givenBack = { givenBack() }
    it.choice.onTight = { tight ->
      onTight(tight)
      fill(it)
    }
    fill(it)
  }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    (component as? HeaderScopes)?.let { fill(it) }
  }
}

/** Words beside a window's title, dim: the thread the window is about. */
internal class DimTitleAction(private val words: () -> String?) : DumbAwareAction(), CustomComponentAction {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    val now = words()
    e.presentation.isVisible = !now.isNullOrBlank()
    e.presentation.isEnabled = false
    e.presentation.text = now.orEmpty()
  }

  override fun actionPerformed(e: AnActionEvent) {}

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent =
    DimTitle().apply { say(presentation.text.orEmpty()) }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    (component as? DimTitle)?.let {
      it.say(presentation.text.orEmpty())
      it.isVisible = presentation.isVisible
    }
  }
}

/** How an icon button of a header looks now: its [icon], its [name] for a screen reader, its tooltip [tip], and whether a press does something. */
internal data class HeaderIconLook(val icon: Icon, val name: String, val tip: String, val enabled: Boolean = true, val description: String? = null)

/**
 * An icon button of a header, with no outline: a ground under the pointer and a ring round it for the keyboard. It is
 * a Swing button. So it is a push button to a screen reader, has a click action, and takes Space. It answers a click
 * of the primary mouse button only. [onPress] runs on each press. The tooltip is the one of the component, and the accessible
 * name and description are set from the look ([show]).
 */
internal class HeaderIconButton(onPress: (HeaderIconButton) -> Unit) : javax.swing.JButton() {
  private var hovered = false

  init {
    isOpaque = false
    isContentAreaFilled = false
    isBorderPainted = false
    isFocusPainted = false
    isFocusable = true
    border = JBUI.Borders.empty()
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    addActionListener { onPress(this) }
    addMouseListener(object : MouseAdapter() {
      override fun mouseEntered(e: MouseEvent) {
        hovered = true
        repaint()
      }

      override fun mouseExited(e: MouseEvent) {
        hovered = false
        repaint()
      }
    })
    addFocusListener(object : java.awt.event.FocusAdapter() {
      override fun focusGained(e: java.awt.event.FocusEvent) = repaint()
      override fun focusLost(e: java.awt.event.FocusEvent) = repaint()
    })
    // The button of the platform's look takes Space; Enter presses it too, as in a header of the platform.
    registerKeyboardAction({ click() }, javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ENTER, 0), WHEN_FOCUSED)
  }

  /** Presses the button when it can be pressed. */
  fun click() {
    if (isEnabled) doClick(0)
  }

  /** Draws [look]. */
  fun show(look: HeaderIconLook) {
    icon = look.icon
    isEnabled = look.enabled
    toolTipText = look.tip
    getAccessibleContext().accessibleName = look.name
    getAccessibleContext().accessibleDescription = look.description ?: look.tip
    cursor = if (look.enabled) Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) else Cursor.getDefaultCursor()
    revalidate()
    repaint()
  }

  override fun getPreferredSize(): java.awt.Dimension = java.awt.Dimension(JBUI.scale(SIDE), JBUI.scale(SIDE))
  override fun getMinimumSize(): java.awt.Dimension = preferredSize
  override fun getMaximumSize(): java.awt.Dimension = preferredSize

  override fun paintComponent(g: Graphics) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      val arc = JBUI.scale(6) * 2
      if (hovered && isEnabled) {
        g2.color = J3Colors.hover
        g2.fillRoundRect(0, 0, width, height, arc, arc)
      }
      if (isFocusOwner) {
        g2.color = JBUI.CurrentTheme.Focus.focusColor()
        g2.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
      }
      val now = icon ?: return
      val drawn = if (isEnabled) now else com.intellij.openapi.util.IconLoader.getDisabledIcon(now)
      drawn.paintIcon(this, g2, (width - drawn.iconWidth) / 2, (height - drawn.iconHeight) / 2)
    }
    finally {
      g2.dispose()
    }
  }

  private companion object {
    /** The side of the button, at a scale of one: as the icon buttons of the platform's headers are. */
    const val SIDE = 22
  }
}

/**
 * An icon button in the header of a window, as the boards draw it. [look] says its icon, name and tooltip.
 * A press runs [press] with the button, for a menu under it. It is not drawn while [look] is null. Tab reaches it.
 */
internal class HeaderIconAction(private val look: () -> HeaderIconLook?, private val press: (JComponent) -> Unit) : DumbAwareAction(), CustomComponentAction {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    val now = look()
    e.presentation.isVisible = now != null
    e.presentation.isEnabled = now?.enabled == true
    e.presentation.text = now?.name.orEmpty()
    e.presentation.description = now?.tip
  }

  override fun actionPerformed(e: AnActionEvent) {}

  /** The buttons that were made for this action. One that is gone is forgotten. */
  private val made = java.util.Collections.newSetFromMap(java.util.WeakHashMap<HeaderIconButton, Boolean>())

  /** Says the look in every header now: the toolbar asks [update] only now and then. */
  fun refresh() {
    for (button in made) fill(button)
  }

  /** The button that is on show, for a menu to open under: null when none is. */
  fun anchor(): JComponent? = made.firstOrNull { it.isShowing }

  private fun fill(button: HeaderIconButton) {
    val now = look()
    button.isVisible = now != null
    if (now == null) return
    button.show(now)
    button.parent?.revalidate()
  }

  /** For a dev run: presses the button that is drawn, when it can be pressed. Says where it is: `header`, or `none`. */
  fun pressDrawn(): String {
    val button = made.firstOrNull { it.isShowing } ?: return "none"
    button.click()
    return "header"
  }

  /** For a dev run: the name and the tooltip of the button that is drawn, or `none`. */
  fun said(): String = made.firstOrNull { it.isShowing }?.let { "${it.accessibleContext.accessibleName} '${it.toolTipText}'" } ?: "none"

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent = HeaderIconButton { press(it) }.also {
    made += it
    fill(it)
  }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    (component as? HeaderIconButton)?.let { fill(it) }
  }
}

/**
 * The totals of Changes at the right of its header: `+12 −2`, the added lines green and the removed ones red. The
 * count of files is its tooltip. With no line counted it says the count itself, dim. While a refresh runs after the
 * first read, the turning mark stands before it ([turning]).
 */
internal class TotalsAction(private val totals: () -> j3.ui.right.HeaderTotals?, private val turning: () -> Boolean = { false }) : DumbAwareAction(), CustomComponentAction {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    // Always in the toolbar: the toolbar asks this only now and then, and its label hides itself while there is nothing to say.
    e.presentation.isVisible = true
    e.presentation.text = totals()?.tip.orEmpty()
  }

  override fun actionPerformed(e: AnActionEvent) {}

  private val made = java.util.Collections.newSetFromMap(java.util.WeakHashMap<com.intellij.ui.SimpleColoredComponent, Boolean>())

  /** Whether the totals give way to the select beside them: they are not drawn, and the select says their words. */
  var hidden: Boolean = false
    private set

  /** The width the totals had when they last showed. */
  private var shownWidth = 0

  /** Hides or shows the totals. */
  fun hide(on: Boolean) {
    if (hidden == on) return
    hidden = on
    refresh()
  }

  /** The width that hiding the totals gave back; 0 while they show. */
  fun givenBack(): Int = if (hidden) shownWidth else 0

  /** The words of the totals, with the count of files: for the select to say while they are hidden. */
  fun words(): String? = totals()?.let { listOfNotNull(it.added, it.removed).joinToString(" ").let { lines -> if (lines.isEmpty()) it.tip else "$lines, ${it.tip}" } }

  /** Says the totals in every header now: the toolbar asks [update] only now and then. */
  fun refresh() {
    for (label in made) fill(label)
  }

  private fun fill(label: com.intellij.ui.SimpleColoredComponent) {
    val now = totals()
    val turns = turning()
    label.isVisible = (now != null || turns) && !hidden
    // `clear` takes the icon away too: the turning mark is set after it.
    label.clear()
    label.icon = if (turns) com.intellij.ui.AnimatedIcon.Default.INSTANCE else null
    if (now != null) {
      val lines = listOfNotNull(now.added, now.removed)
      if (lines.isEmpty()) label.append(now.tip, com.intellij.ui.SimpleTextAttributes(com.intellij.ui.SimpleTextAttributes.STYLE_PLAIN, J3Colors.dim))
      now.added?.let { label.append(it, com.intellij.ui.SimpleTextAttributes(com.intellij.ui.SimpleTextAttributes.STYLE_PLAIN, J3Colors.green)) }
      now.removed?.let { label.append(if (now.added == null) it else " $it", com.intellij.ui.SimpleTextAttributes(com.intellij.ui.SimpleTextAttributes.STYLE_PLAIN, J3Colors.red)) }
    }
    label.toolTipText = now?.tip
    label.accessibleContext.accessibleName = listOfNotNull(now?.added, now?.removed).joinToString(" ").ifEmpty { now?.tip.orEmpty() }
    label.accessibleContext.accessibleDescription = now?.tip
    if (!hidden && label.isVisible) shownWidth = label.preferredSize.width
    label.parent?.revalidate()
    label.parent?.repaint()
  }

  /** For a dev run: the totals' visibility and width as the toolbar sees them: `visible=false width=0`, or `none`. */
  fun sizeSaid(): String = made.firstOrNull { it.isShowing }?.let { "visible=${it.isVisible} width=${it.width} wants=${it.preferredSize.width} shown=$shownWidth hidden=$hidden" } ?: "none"

  /** For a dev run: what the header says, or `none`. */
  fun said(): String = made.firstOrNull { it.isShowing }?.let { "${it.getCharSequence(true)} '${it.toolTipText}'" } ?: "none"

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent =
    // While the totals are hidden they ask for no width at all, whatever the toolbar does with the component's visibility.
    object : com.intellij.ui.SimpleColoredComponent() {
      override fun getPreferredSize(): java.awt.Dimension = if (hidden) java.awt.Dimension() else super.getPreferredSize()
      override fun getMinimumSize(): java.awt.Dimension = preferredSize
    }.apply {
      isOpaque = false
      font = JBUI.Fonts.smallFont()
      border = JBUI.Borders.emptyRight(8)
    }.also {
      made += it
      fill(it)
    }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    (component as? com.intellij.ui.SimpleColoredComponent)?.let { fill(it) }
  }
}
