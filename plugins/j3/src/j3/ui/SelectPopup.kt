package j3.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.Toggleable
import com.intellij.openapi.actionSystem.impl.PresentationFactory
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.ui.popup.ListPopupStep
import com.intellij.openapi.ui.popup.PopupStep
import com.intellij.ui.popup.ActionPopupOptions
import com.intellij.ui.popup.PopupFactoryImpl
import com.intellij.ui.popup.WizardPopup
import com.intellij.ui.popup.list.ListPopupImpl
import com.intellij.util.ui.JBUI
import j3.ui.kit.KitColor
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwingType
import j3.ui.kit.swingColor
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.RoundRectangle2D
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import javax.swing.border.AbstractBorder

/**
 * How the next list opens. A closed select that was given a key says it here before it opens its popup, and
 * [selectPopup] takes it. On the UI thread only.
 */
internal val NextOpening = Opening()

/**
 * A popup that lists the actions of [group], with the look of a select's list ([selectLook]): the ground, the
 * rounded line, the padding, rows with rounded corners. Only the row under the pointer or the keys is filled; the
 * chosen row has a tick at its end ([endTick]). Keys, the search by typing and submenus are the platform's. In a
 * list where several rows can be ticked ([multi]) the tick stands before the words. [showDisabled] keeps the actions that are off in the list.
 * With [icons] each row has j3's line icon before its words ([RowIcon], else [menuIcon]), its submenus too.
 */
fun selectPopup(title: String?, group: ActionGroup, context: DataContext, showDisabled: Boolean = false, multi: Boolean = false, icons: Boolean = false): ListPopup {
  val options = ActionPopupOptions.forAid(JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, showDisabled, -1, null)
  val popup = SelectActionPopup(title, group, context, options, multi, icons)
  NextOpening.take()?.let { popup.openAt(it) }
  return popup
}

/** The rows of [popup] as they are drawn, for a dev run: `label`, with `*` for a chosen row and `-` for one that is off. */
internal fun popupRowsSaid(popup: ListPopup): List<String> {
  val step = popup.listStep
  @Suppress("UNCHECKED_CAST") val values = (step as ListPopupStep<Any?>).values
  return values.map { value -> (if (chosenRow(value)) "*" else "") + (if (!rowEnabled(step, value)) "-" else "") + step.getTextFor(value) }
}

/** The submenu that a press of the row [value] of [popup] opens, with [step], made as the press makes it and not shown: for a dev run. */
internal fun submenuForDev(popup: ListPopup, step: PopupStep<*>, value: Any?): ListPopupImpl? = (popup as? SelectActionPopup)?.submenu(step, value) as? ListPopupImpl

private fun chosenRow(value: Any?): Boolean = (value as? PopupFactoryImpl.ActionItem)?.getClientProperty(Toggleable.SELECTED_KEY) == true

private fun rowEnabled(step: ListPopupStep<Any?>, value: Any?): Boolean = step.isSelectable(value) && (value as? PopupFactoryImpl.ActionItem)?.isEnabled != false

private class SelectActionPopup : PopupFactoryImpl.ActionGroupPopup {
  private val context: DataContext
  val multi: Boolean

  /** Whether each row has a line icon before its words. */
  val icons: Boolean

  /** The title, drawn as a heading above the first row ([headingsAbove]): the platform's own title is a band of another ground. */
  val heading: String?

  constructor(title: String?, group: ActionGroup, context: DataContext, options: ActionPopupOptions, multi: Boolean, icons: Boolean) :
    super(null, null, group, context, ActionPlaces.POPUP, PresentationFactory(), options, null) {
    this.context = context
    this.multi = multi
    this.icons = icons
    this.heading = title
    dress()
  }

  /** A submenu of a popup: the same look. */
  constructor(parent: WizardPopup?, step: ListPopupStep<*>, context: DataContext, multi: Boolean, icons: Boolean) : super(parent, step, null, context, -1) {
    this.context = context
    this.multi = multi
    this.icons = icons
    this.heading = null
    dress()
  }

  // What stands above a row, a heading or a line, is no row: a click on it chooses nothing.
  override fun handleSelect(handleFinalChoices: Boolean, e: java.awt.event.InputEvent?) {
    if (e is java.awt.event.MouseEvent && onWhatIsAbove(e)) return
    super.handleSelect(handleFinalChoices, e)
  }

  private fun onWhatIsAbove(e: java.awt.event.MouseEvent): Boolean {
    val index = list.locationToIndex(e.point)
    if (index < 0) return false
    val bounds = list.getCellBounds(index, index) ?: return false
    @Suppress("UNCHECKED_CAST") val renderer = list.cellRenderer as ListCellRenderer<Any?>
    val cell = renderer.getListCellRendererComponent(list, list.model.getElementAt(index), index, false, false) as? JComponent ?: return false
    val above = cell.getClientProperty(ABOVE_ROW) as? Int ?: return false
    return aboveRow(e.y - bounds.y, above)
  }

  // Asked by the platform while this popup is being made: the renderer reads this popup only when it draws.
  override fun getListElementRenderer(): ListCellRenderer<*> = SelectPopupRenderer(this, super.getListElementRenderer())

  /** How the list opens, when a key on a closed select opened it: applied when the popup is shown. */
  private var opening: OpenHow? = null

  // After the platform has put the keys on its own first row.
  override fun afterShowSync() {
    super.afterShowSync()
    opening?.let { place(it) }
    opening = null
  }

  override fun createPopup(parent: WizardPopup?, step: PopupStep<*>?, parentValue: Any?): WizardPopup =
    if (step is ListPopupStep<*>) SelectActionPopup(parent, step, context, multi, icons) else super.createPopup(parent, step, parentValue)

  /** The submenu that a press of the row [value] opens, made the same way and not shown: for a dev run. */
  fun submenu(step: PopupStep<*>, value: Any?): WizardPopup = createPopup(this, step, value)

  private fun dress() {
    val look = selectLook(focused = false, open = true, enabled = true, placeholder = false, dark = darkTheme()).list
    val ground = Color(look.ground)
    list.background = ground
    // The rows stand in the list's padding; the line is drawn round all of it.
    list.border = JBUI.Borders.empty(look.padding)
    content.background = ground
    // The whole of the popup's bounds has the ground, the corners outside the rounded line too: nothing behind shows.
    (content as? JComponent)?.isOpaque = true
    // The list's own drawing fills the whole cell of the row under the keys or the pointer, square and edge to edge,
    // the line above the row with it, before a row is drawn. A row's ground is the row's own ([SelectPopupRenderer]):
    // the list's fill is made the list's ground, and its hover fill is switched off.
    com.intellij.ui.ClientProperty.put(list, com.intellij.ui.render.RenderingUtil.CUSTOM_SELECTION_BACKGROUND, java.util.function.Supplier { ground })
    com.intellij.ui.ClientProperty.put(list, com.intellij.ui.render.RenderingUtil.PAINT_HOVERED_BACKGROUND, false)
    content.border = PopupLine(look.line, look.radius)
    generateSequence(list.parent) { it.parent }.takeWhile { it !== content.parent }.forEach { it.background = ground }
    // A row can say why it is off under the pointer ([RowTip]): the list asks the row it draws.
    javax.swing.ToolTipManager.sharedInstance().registerComponent(list)
  }

  /** Puts the keys' row where the key that opened the list asks for it: see [rowOnOpen] and [rowOnTyped]. */
  fun openAt(how: OpenHow) {
    opening = how
    place(how)
  }

  private fun place(how: OpenHow) {
    @Suppress("UNCHECKED_CAST") val step = listStep as ListPopupStep<Any?>
    val values = step.values
    val current = values.indexOfFirst { chosenRow(it) }
    val typed = how.typed
    val row = if (typed != null) rowOnTyped(values.map { step.getTextFor(it) }, typed, current) else rowOnOpen(current, values.size, how.key)
    if (row in values.indices && rowEnabled(step, values[row])) list.selectedIndex = row
  }
}

/** The line round a popup: rounded as the list of a select is. */
private class PopupLine(private val rgb: Int, private val radius: Int) : AbstractBorder() {
  override fun paintBorder(c: Component, g: Graphics, x: Int, y: Int, width: Int, height: Int) {
    val g2 = g.create() as Graphics2D
    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
    g2.color = Color(rgb)
    val arc = JBUI.scale(radius * 2).toFloat()
    g2.draw(RoundRectangle2D.Float(x + 0.5f, y + 0.5f, width - 1f, height - 1f, arc, arc))
    g2.dispose()
  }

  override fun getBorderInsets(c: Component) = JBUI.insets(MENU_LOOK.line)
}

/**
 * A row of a popup, drawn from [popupRowLook]: rounded, the row under the pointer or the keys filled, the chosen
 * row with a tick at its end. A separator, and its heading when it has one, stand above the row they belong to.
 */
private class SelectPopupRenderer(private val popup: SelectActionPopup, private val platform: ListCellRenderer<*>) : ListCellRenderer<Any?> {
  override fun getListCellRendererComponent(list: JList<out Any?>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean): Component {
    @Suppress("UNCHECKED_CAST") val step = popup.listStep as ListPopupStep<Any?>
    val dark = darkTheme()
    val item = value as? PopupFactoryImpl.ActionItem
    // A row with buttons of its own is the platform's to draw: its buttons take clicks, and must be seen.
    if (item != null && item.inlineItems.isNotEmpty()) {
      @Suppress("UNCHECKED_CAST") return (platform as ListCellRenderer<Any?>).getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
    }
    val enabled = rowEnabled(step, value)
    val chosen = chosenRow(value)
    val multi = popup.multi
    // Several rows can be ticked: the tick says which, and no row is "the chosen one".
    val look = popupRowLook(chosen = chosen && !multi, under = isSelected, enabled = enabled, dark = dark)
    val type = KitSwingType(list.font)
    val hint = swingColor(popupHint(enabled, look.ground != null), dark)

    val own = item?.getIcon(false)
    val text = step.getTextFor(value)
    val named = item?.action as? RowIcon
    // The line icon of the row in a menu with icons; the room of one for a row that has none.
    val line = if (!popup.icons) null else named?.rowIcon ?: menuIcon(text)?.let { MenuIcons.of(it) } ?: MenuIcons.room
    val words = JLabel(text).apply {
      font = if (named?.bold == true) list.font.deriveFont(java.awt.Font.BOLD) else list.font
      foreground = Color(look.text)
      isOpaque = false
      icon = when (rowPicture(multi, chosen, toggle = item?.action is Toggleable, own = own != null, ownEmpty = own is com.intellij.util.ui.EmptyIcon, line = line != null)) {
        RowPicture.TICK -> AllIcons.Actions.Checked
        RowPicture.TICK_ROOM -> TICK_ROOM
        RowPicture.OWN -> own
        RowPicture.LINE -> line
        RowPicture.NONE -> null
      }
      iconTextGap = JBUI.scale(if (line != null) KitSpace.s2 else KitSpace.s1_5)
    }
    val mark: JComponent? = when {
      step.hasSubstep(value) || item?.action is OpensList -> JLabel(AllIcons.Icons.Ide.MenuArrow)
      else -> item?.shortcut?.let { KeymapUtil.getFirstKeyboardShortcutText(it) }?.takeIf { it.isNotEmpty() }?.let { key ->
        JLabel(key).apply {
          font = type.secondary
          foreground = hint
        }
      }
    }
    // The chosen row of a list of which one is chosen: a tick at its end, after its key when it has one. No ground says it.
    val tick = if (endTick(multi, chosen)) JLabel(AllIcons.Actions.Checked).apply { accessibleContext.accessibleName = "chosen" } else null
    val end: JComponent? = when {
      tick == null -> mark
      mark == null -> tick
      else -> JPanel(java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, JBUI.scale(KitSpace.s2), 0)).apply {
        isOpaque = false
        add(mark)
        add(tick)
      }
    }
    val ground = look.ground
    val separator = step.getSeparatorAbove(value)
    val headings = headingsAbove(index, popup.heading, separator?.text)
    val menu = MENU_LOOK
    // The headings above the row, when it has any: captions as the section labels of the boards.
    val captions = if (headings.isEmpty()) null else JPanel().apply {
      layout = javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS)
      isOpaque = false
      for ((place, heading) in headings.withIndex()) add(JLabel(heading).apply {
        font = type.secondary
        foreground = swingColor(KitColor.InkMuted, dark)
        alignmentX = Component.LEFT_ALIGNMENT
        border = JBUI.Borders.empty(if (index == 0 && place == 0) KitSpace.s0_5 else KitSpace.s2, menu.padX, KitSpace.s0_5, menu.padX)
      })
    }
    // What stands above the row in its cell: its headings, or the line of a bare separator; nothing above the first row.
    val above = captions?.preferredSize?.height ?: if (separator != null && index != 0) JBUI.scale(menu.above) else 0
    // One component is the whole cell, and draws the line and the ground itself, each where it belongs in the cell.
    return object : JPanel(BorderLayout(JBUI.scale(KitSpace.s4), 0)) {
      override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        if (captions == null && above > 0) {
          // As wide as the rows' grounds.
          g2.color = swingColor(KitColor.Border, dark)
          g2.fillRect(0, JBUI.scale(menu.linePad), width, JBUI.scale(menu.line))
        }
        if (ground != null) {
          val (top, tall) = rowGround(height, above)
          g2.color = Color(ground)
          val arc = JBUI.scale(menu.rowRadius * 2).toFloat()
          g2.fill(RoundRectangle2D.Float(0f, top.toFloat(), width.toFloat(), tall.toFloat(), arc, arc))
        }
        g2.dispose()
      }

      override fun doLayout() {
        super.doLayout()
        // The captions stand in the room above the row, whatever lays this cell out.
        captions?.setBounds(0, 0, width, above)
      }
    }.apply {
      isOpaque = false
      border = JBUI.Borders.empty(menu.padY, menu.padX).let { inner -> javax.swing.BorderFactory.createCompoundBorder(javax.swing.BorderFactory.createEmptyBorder(if (captions == null) above else 0, 0, 0, 0), inner) }
      // A note stands right after the words, dim: the count of a project's threads.
      val note = (item?.action as? RowNote)?.note?.takeIf { it.isNotEmpty() }
      val why = (item?.action as? RowWhy)?.why?.takeIf { it.isNotEmpty() }
      // The reason starts under the words, past the icon.
      if (why != null) add(JPanel(BorderLayout()).apply {
        isOpaque = false
        add(words, BorderLayout.CENTER)
        add(JLabel(why).apply {
          font = type.secondary
          foreground = hint
          border = javax.swing.BorderFactory.createEmptyBorder(0, words.icon?.let { it.iconWidth + words.iconTextGap } ?: 0, 0, 0)
        }, BorderLayout.SOUTH)
      }, BorderLayout.CENTER)
      else if (note == null) add(words, BorderLayout.CENTER)
      else add(JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, 0)).apply {
        isOpaque = false
        add(words)
        add(JLabel(note).apply {
          font = list.font
          foreground = hint
          border = JBUI.Borders.emptyLeft(KitSpace.s2)
        })
      }, BorderLayout.CENTER)
      end?.let { add(it, BorderLayout.EAST) }
      captions?.let { add(it, BorderLayout.NORTH) }
      if (above > 0) putClientProperty(ABOVE_ROW, above)
      toolTipText = rowTipOf(item?.action)
    }
  }
}

/** An action of a popup whose row says a little more after its words, dim: `j3  1`. */
internal interface RowNote {
  val note: String
}

/** An action of a popup whose row says under its words, dim, why it cannot be used now. */
internal interface RowWhy {
  val why: String?
}

/** An action of a popup that says something under the pointer: why its row cannot be used. Its row shows it, also when the row is off. */
internal interface RowTip {
  val tip: String?
}

/** What the row of [action] says under the pointer ([RowTip]); null for nothing. */
internal fun rowTipOf(action: Any?): String? = (action as? RowTip)?.tip?.takeIf { it.isNotEmpty() }

/** An action of a popup with icons that gives its own line icon, a project's dot or a workspace's mark; and words in bold. */
internal interface RowIcon {
  val rowIcon: javax.swing.Icon?
  val bold: Boolean get() = false
}

/** An action of a popup that opens a list of its own when it is chosen: its row has the mark of a row that opens. */
internal interface OpensList

/** On the cell of a row: how high what stands above the row is, its headings and its line. */
private const val ABOVE_ROW = "j3.aboveRow"

/** The room of a tick in a row that has none, so that the words of all rows begin at one place. */
private val TICK_ROOM = com.intellij.util.ui.EmptyIcon.create(AllIcons.Actions.Checked)
