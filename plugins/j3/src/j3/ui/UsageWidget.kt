package j3.ui

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.CustomStatusBarWidget
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import j3.ui.kit.STATUS_USAGE_WIDTH
import j3.ui.kit.StatusSurface
import j3.ui.kit.statusHost
import j3.usage.AccountUsageService
import j3.usage.usageBarText
import j3.usage.usageTooltip
import j3.workspace.J3Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.swing.JComponent

/** The agents' account limits, in the bottom bar: `Claude 5h 42% · week 18%     Codex week 10%`. A click opens the detail. */
internal class UsageWidgetFactory : StatusBarWidgetFactory {
  override fun getId(): String = ID
  override fun getDisplayName(): String = statusWord("usage.widget")
  override fun isAvailable(project: Project): Boolean = J3Workspace.isWorkspace(project)
  override fun createWidget(project: Project, scope: CoroutineScope): StatusBarWidget = UsageWidget(scope)
  override fun canBeEnabledOn(statusBar: StatusBar): Boolean = true

  companion object {
    const val ID = "j3.Usage"
  }
}

private class UsageWidget(private val scope: CoroutineScope) : CustomStatusBarWidget {
  private val service = AccountUsageService.getInstance()
  private val button = StatusSurface().action("", STATUS_USAGE_WIDTH) { open() }

  override fun ID(): String = UsageWidgetFactory.ID
  override fun getComponent(): JComponent = button

  private fun open() {
    UsagePopup.show(button, scope, service)
  }

  override fun install(statusBar: StatusBar) {
    button.statusHost(statusBar.component)
    fun update() {
      val usage = service.usage.value
      val now = System.currentTimeMillis() / 1000
      button.text = usageBarText(usage, now).ifEmpty { statusWord("usage.empty") }
      button.toolTipText = usageTooltip(usage, now).ifEmpty { statusWord("usage.hint") }
      statusBar.updateWidget(ID())
    }
    scope.launch(Dispatchers.EDT) { service.usage.collect { update() } }
    // Expired limits leave the bar even when no new report arrives.
    scope.launch(Dispatchers.EDT) {
      while (true) {
        delay(60_000)
        update()
      }
    }
  }
}
