package j3.ui.kit

/** A key of a j3 theme file and what it must resolve to: a token's value in that theme, or a number. */
data class ThemeKey(val key: String, val token: KitColor? = null, val number: Int? = null, val onlyDark: Boolean = false, val onlyLight: Boolean = false)

/**
 * The keys of the plan's Task 5 table: `KitThemeKeysTest` checks them in the theme files, the kit gallery in the
 * running app: the platform draws its trees, popups and tool-window buttons from these, so
 * each must resolve, through the theme's parents and their `*` defaults, to the user's token.
 */
val KIT_THEME_KEYS: List<ThemeKey> = listOf(
  ThemeKey("main-window-bg", KitColor.SurfaceFrame),
  ThemeKey("MainWindow.background", KitColor.SurfaceFrame),
  ThemeKey("layer-0-bg", KitColor.SurfaceIsland, onlyDark = true),
  ThemeKey("tool-window-bg", KitColor.SurfaceIsland),
  ThemeKey("ToolWindow.background", KitColor.SurfaceIsland),
  ThemeKey("Panel.background", KitColor.SurfaceIsland),
  ThemeKey("layer-0-border", KitColor.Border),
  ThemeKey("Borders.color", KitColor.Border),
  ThemeKey("layer-1-bg", KitColor.SurfaceControl, onlyDark = true),
  ThemeKey("control-bg-raised", KitColor.SurfaceControl),
  ThemeKey("toolbar-bg-hovered", KitColor.SurfaceControl),
  ThemeKey("ActionButton.hoverBackground", KitColor.SurfaceControl),
  ThemeKey("layer-1-border", KitColor.BorderStrong),
  ThemeKey("control-border", KitColor.BorderStrong),
  ThemeKey("Popup.borderColor", KitColor.BorderStrong),
  ThemeKey("text-default", KitColor.Ink),
  ThemeKey("*.foreground", KitColor.Ink),
  ThemeKey("text-muted", KitColor.InkMuted),
  ThemeKey("text-secondary", KitColor.InkSubtle),
  ThemeKey("Label.infoForeground", KitColor.InkSubtle),
  ThemeKey("accent-brand-bg", KitColor.Accent),
  ThemeKey("accent-brand-border", KitColor.Accent),
  ThemeKey("*.focusColor", KitColor.Accent),
  ThemeKey("selection-bg-active", KitColor.Selection),
  ThemeKey("List.selectionBackground", KitColor.Selection),
  ThemeKey("toolbar-selected-bg", KitColor.Selection),
  ThemeKey("MainToolbar.background", KitColor.SurfaceFrame),
  ThemeKey("MainToolbar.frameHeight", number = 44),
  ThemeKey("MainToolbar.Button.iconSize.compact", number = TOOL_ICON_SIZE),
  ThemeKey("MainToolbar.fontSizeOffset.compact", number = 0),
  ThemeKey("StripeToolbar.Button.iconSize.compact", number = TOOL_ICON_SIZE),
  ThemeKey("StatusBar.background", KitColor.SurfaceFrame),
  ThemeKey("StatusBar.Widget.foreground", KitColor.InkMuted),
  ThemeKey("StatusBar.Widget.hoverForeground", KitColor.Ink),
  ThemeKey("StatusBar.Widget.hoverBackground", KitColor.SurfaceControl),
  ThemeKey("StatusBar.Breadcrumbs.foreground", KitColor.InkMuted),
  ThemeKey("StripeToolbar.Button.iconSize", number = TOOL_ICON_SIZE),
  ThemeKey("Button.ToolWindow.arc", number = KitRadius.card * 2),
  ThemeKey("ToolWindow.Button.foreground", KitColor.InkMuted),
  ThemeKey("ToolWindow.Button.hoverBackground", KitColor.SurfaceControl),
  ThemeKey("ToolWindow.Button.selectedBackground", KitColor.Selection),
  ThemeKey("ToolWindow.Button.selectedForeground", KitColor.Ink, onlyLight = true),
  ThemeKey("Island.arc", number = KitRadius.panel * 2),
  ThemeKey("Island.borderWidth", number = FRAME_GAP),
)

