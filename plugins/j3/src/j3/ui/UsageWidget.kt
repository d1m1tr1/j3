package j3.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.util.Consumer
import j3.usage.AccountUsageService
import j3.usage.usageBarText
import j3.usage.usageTooltip
import j3.workspace.J3Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.awt.Component
import java.awt.event.MouseEvent

/** The agents' account limits, in the bottom bar: `Claude 5h 42% · week 18%     Codex week 10%`. A click opens the detail. */
internal class UsageWidgetFactory : StatusBarWidgetFactory {
  override fun getId(): String = ID
  override fun getDisplayName(): String = "Agent Usage"
  override fun isAvailable(project: Project): Boolean = J3Workspace.isWorkspace(project)
  override fun createWidget(project: Project, scope: CoroutineScope): StatusBarWidget = UsageWidget(scope)
  override fun canBeEnabledOn(statusBar: StatusBar): Boolean = true

  companion object {
    const val ID = "j3.Usage"
  }
}

private class UsageWidget(private val scope: CoroutineScope) : StatusBarWidget, StatusBarWidget.TextPresentation {
  private val service = AccountUsageService.getInstance()
  private var statusBar: StatusBar? = null

  override fun ID(): String = UsageWidgetFactory.ID
  override fun getPresentation(): StatusBarWidget.WidgetPresentation = this

  override fun install(statusBar: StatusBar) {
    this.statusBar = statusBar
    scope.launch { service.usage.collect { statusBar.updateWidget(ID()) } }
    // "resets in…" and windows that run out move with the clock, not with the numbers.
    scope.launch {
      while (true) {
        delay(60_000)
        statusBar.updateWidget(ID())
      }
    }
  }

  private fun now() = System.currentTimeMillis() / 1000

  override fun getText(): String = usageBarText(service.usage.value, now()).ifEmpty { "Usage: nothing reported yet" }

  override fun getTooltipText(): String =
    usageTooltip(service.usage.value, now()).ifEmpty { "Agents report their limits as they work. Click for details." }

  override fun getAlignment(): Float = Component.RIGHT_ALIGNMENT

  override fun getClickConsumer(): Consumer<MouseEvent> = Consumer { event -> UsagePopup.show(event.component, scope, service) }
}
