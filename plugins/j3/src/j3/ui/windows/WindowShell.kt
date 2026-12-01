package j3.ui.windows

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.ex.ActionManagerEx
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.openapi.wm.ex.ToolWindowManagerEx
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.openapi.wm.impl.DesktopLayout
import com.intellij.openapi.wm.impl.ToolWindowImpl
import com.intellij.openapi.wm.impl.WindowInfoImpl
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.atomic.AtomicBoolean

private val LOG = logger<J3WindowShell>()

private const val VERSION_KEY = "j3.layout.version"
private const val PLACED_KEY = "j3.layout.placed"

/** The j3 action whose key shows and hides each window. The stripe button's tooltip names that key. */
private val TOGGLE_ACTIONS = WINDOW_KEYS.associate { it.window to it.action }

/**
 * Keeps the tool windows of the j3 window as the boards draw them. Each window of the boards is put in its place
 * once per layout version: after that the user's own changes to position and visibility are kept. A platform window
 * that the boards do not show is made unavailable, whenever it turns up.
 */
@Service(Service.Level.PROJECT)
internal class J3WindowShell(private val project: Project, private val scope: CoroutineScope) {
  private val pending = AtomicBoolean()
  private val dressed = HashSet<String>()

  fun start() {
    project.messageBus.connect(scope).subscribe(ToolWindowManagerListener.TOPIC, object : ToolWindowManagerListener {
      override fun toolWindowsRegistered(ids: List<String>, toolWindowManager: ToolWindowManager) = later()
      override fun stateChanged(toolWindowManager: ToolWindowManager) = later()
    })
    later()
    // The number keys of the windows: said once, or taken off when the user reverted them.
    WindowKeysStart.start(project)
  }

  /** Not inside the platform's own change of a window: after it, and once for all that came together. */
  private fun later() {
    if (!pending.compareAndSet(false, true)) return
    ToolWindowManager.getInstance(project).invokeLater {
      pending.set(false)
      if (!project.isDisposed) apply()
    }
  }

  private fun apply() {
    val manager = ToolWindowManagerEx.getInstanceEx(project)
    val ids = manager.toolWindowIds.toList()
    for (id in ids) {
      val window = manager.getToolWindow(id) ?: continue
      // The Plan window is on its stripe only while the thread in front has a plan, also when the platform brought it back.
      if (id == J3Window.PLAN.id) project.getService(PlanWindowFollow::class.java).showOnStripe()
      when (windowRule(id)) {
        WindowRule.UNAVAILABLE -> if (window.isAvailable) window.setAvailable(false)
        WindowRule.OFF_STRIPE -> {}
        WindowRule.PLACED -> if (dressed.add(id)) J3Window.of(id)?.let { known ->
          window.stripeTitle = known.title
          window.setIcon(J3Icons.of(known))
          keepHeaderIcons(window)
          // The Git log follows where the user is, and its header says where that is.
          if (known == J3Window.GIT_LOG) project.getService(GitLogFollow::class.java).dress(window)
          TOGGLE_ACTIONS[known]?.let { ActionManagerEx.getInstanceEx().bindShortcuts(it, com.intellij.ide.actions.ActivateToolWindowAction.Manager.getActionIdForToolWindow(id)) }
        }
      }
    }
    val properties = if (layoutPerWindow(j3.workspace.J3Workspace.workspaceIdOf(project))) PropertiesComponent.getInstance(project) else PropertiesComponent.getInstance()
    val saved = properties.getInt(VERSION_KEY, 0).takeIf { it > 0 }
    val placed = properties.getList(PLACED_KEY).orEmpty().toSet()
    val now = toPlace(saved, placed, ids)
    // The commit window is open only while the user commits: its button leaves the stripe when it is closed.
    val offStripe = ids.filter { id -> windowRule(id) == WindowRule.OFF_STRIPE && manager.getToolWindow(id)?.let { it.isShowStripeButton && !it.isVisible } == true }
    if (now.isEmpty() && offStripe.isEmpty()) return
    // The platform takes a window that the new layout does not name off its stripe, so every window is named.
    val current = manager.getLayout().copy()
    val infos = HashMap(current.getInfos())
    for (id in ids) {
      if (id !in infos) ((manager.getToolWindow(id) as? ToolWindowImpl)?.windowInfo as? WindowInfoImpl)?.let { infos[id] = it.copy() }
    }
    val layout = DesktopLayout(infos, current.unifiedWeights)
    for (id in offStripe) infos[id]?.isShowStripeButton = false
    for ((id, placement) in layoutFor(now)) {
      val info = infos[id] ?: continue
      if (placement == null) continue
      info.anchor = platformAnchor(placement.anchor)
      info.isSplit = placement.secondary
      info.order = J3Window.of(id)?.let(::platformOrder) ?: placement.order
      info.weight = placement.weight
      info.isVisible = placement.visible
      info.isShowStripeButton = true
      info.type = ToolWindowType.DOCKED
      if (setsStripeWidth(saved)) layout.setUnifiedAnchorWeight(info.anchor, placement.weight)
      // A window that comes after the layout was applied stands beside the window the boards draw before it, on the
      // stripe where the user has that one now; the others keep the order the user gave them, and move one on where they must.
      val known = J3Window.of(id)
      if (!needsLayout(saved) && known != null) {
        val standing = infos.filter { (other, _) -> other != id && other !in now }.mapNotNull { (other, its) -> standingOf(its)?.let { other to it } }.toMap()
        val later = laterPlace(known, standing)
        val beside = known.drawnAfter?.id?.takeIf { it in standing }?.let { infos[it] }
        info.anchor = platformAnchor(later.anchor)
        info.isSplit = later.secondary
        // On the stripe of the window it stands beside, it is as wide as that one.
        if (beside != null) info.weight = beside.weight
        for ((other, order) in later.orders) infos[other]?.order = order
      }
    }
    // A window that came after the layout was applied stands in its place among those that were there: they move on in the row.
    manager.setLayout(layout)
    if (now.isEmpty()) return
    properties.setValue(VERSION_KEY, maxOf(LAYOUT_VERSION, saved ?: 0), 0)
    properties.setList(PLACED_KEY, ((if (needsLayout(saved)) emptySet() else placed) + now).sorted())
    LOG.info("j3 layout: placed $now (version $LAYOUT_VERSION)")
  }
}

private fun platformAnchor(anchor: Anchor): ToolWindowAnchor = when (anchor) {
  Anchor.LEFT -> ToolWindowAnchor.LEFT
  Anchor.RIGHT -> ToolWindowAnchor.RIGHT
  Anchor.BOTTOM -> ToolWindowAnchor.BOTTOM
}

/** Where the platform has a window, in j3's words; null on a side the j3 window has no stripe for. */
private fun standingOf(info: WindowInfoImpl): Standing? {
  val anchor = when (info.anchor) {
    ToolWindowAnchor.LEFT -> Anchor.LEFT
    ToolWindowAnchor.RIGHT -> Anchor.RIGHT
    ToolWindowAnchor.BOTTOM -> Anchor.BOTTOM
    else -> return null
  }
  return Standing(anchor, info.isSplit, info.order)
}
