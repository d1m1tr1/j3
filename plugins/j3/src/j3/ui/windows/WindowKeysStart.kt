package j3.ui.windows

import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.keymap.ex.KeymapManagerEx
import com.intellij.openapi.project.Project
import j3.settings.J3SettingsService
import javax.swing.KeyStroke

private val LOG = logger<WindowKeysStart>()

/** The two keymaps the plugin declares its keys in; every other keymap has them from one of the two. */
private const val KEYMAP_DEFAULT = "\$default"
private const val KEYMAP_MAC = "Mac OS X 10.5+"

/**
 * The number keys of the windows at a start of the j3 window ([WINDOW_KEYS]): said once when they took a key from
 * something else, with `Revert`; taken out of the keymap when the user reverted. The choice is in j3's settings.
 * The keymaps are changed in memory only, and only the two the plugin declares its keys in: a keymap of the
 * user's own is never written.
 */
internal object WindowKeysStart {
  private fun shortcut(key: WindowKey, mac: Boolean) = KeyboardShortcut(KeyStroke.getKeyStroke(keyStroke(key, mac)), null)

  /** Whether the keymap in use has the keys as a Mac's keymap does (`⌘3`); false for `Ctrl+3`, null when it has none of them: the user took them all off. Each key is looked at: one that was taken off hides no other. */
  internal fun macKeys(): Boolean? {
    val active = KeymapManager.getInstance().activeKeymap
    for (probe in WINDOW_KEYS) {
      val has = active.getShortcuts(probe.action).toSet()
      if (shortcut(probe, mac = true) in has) return true
      if (shortcut(probe, mac = false) in has) return false
    }
    return null
  }

  /** The added keys the keymap in use still has for j3's windows: after the keys were taken off, those a keymap of the user's own holds for itself. */
  internal fun stillBound(mac: Boolean): List<WindowKey> {
    val active = KeymapManager.getInstance().activeKeymap
    return WINDOW_KEYS.filter { it.added && shortcut(it, mac) in active.getShortcuts(it.action) }
  }

  /** The keys that came with the numbers and that the keymap in use gives to something that is not j3's as well. */
  internal fun replaced(mac: Boolean): List<WindowKey> {
    val active = KeymapManager.getInstance().activeKeymap
    val ours = J3Window.entries.mapTo(HashSet()) { com.intellij.ide.actions.ActivateToolWindowAction.Manager.getActionIdForToolWindow(it.id) }
    return replacedKeys(WINDOW_KEYS) { key -> active.getActionIds(shortcut(key, mac).firstKeyStroke).filter { !isJ3s(it, ours) } }
  }

  /** Takes the keys that came with the numbers out of the two keymaps ([on] false), or puts them back. In memory: the next start reads the plugin's declarations again. */
  internal fun set(on: Boolean) {
    val manager = KeymapManagerEx.getInstanceEx()
    for ((name, mac) in listOf(KEYMAP_DEFAULT to false, KEYMAP_MAC to true)) {
      val keymap = manager.getKeymap(name) ?: continue
      for (key in WINDOW_KEYS.filter { it.added }) {
        val wanted = shortcut(key, mac)
        val has = wanted in keymap.getShortcuts(key.action)
        if (on && !has) keymap.addShortcut(key.action, wanted) else if (!on && has) keymap.removeShortcut(key.action, wanted)
      }
    }
  }

  /** Does what [keysStep] says for this start. Once the settings were read; on the UI thread. */
  fun start(project: Project) {
    val service = J3SettingsService.getInstance()
    service.whenLoaded {
      if (project.isDisposed) return@whenLoaded
      val values = service.values.value
      val mac = macKeys()
      val taken = if (mac == null) emptyList() else replaced(mac)
      when (keysStep(values.windowKeys, values.windowKeysSaid, taken.size, service.firstStart)) {
        KeysStep.NOTHING -> {}
        KeysStep.NOTHING_NEW -> service.change { it.copy(windowKeysSaid = true) }
        KeysStep.TAKE_OFF -> set(on = false)
        KeysStep.ANNOUNCE -> {
          service.change { it.copy(windowKeysSaid = true) }
          announce(project, taken, mac ?: return@whenLoaded)
        }
      }
      LOG.info("j3 window keys: on=${values.windowKeys} said=${values.windowKeysSaid} replaced=${taken.size}")
    }
  }

  private fun group() = NotificationGroupManager.getInstance().getNotificationGroup("j3.threads")

  internal fun announce(project: Project, taken: List<WindowKey>, mac: Boolean): Notification? {
    val text = windowKeysNotice(taken, mac) ?: return null
    val notice = group().createNotification(text, NotificationType.INFORMATION)
    notice.addAction(NotificationAction.createSimpleExpiring(WINDOW_KEYS_REVERT) { revert(project, mac) })
    notice.notify(project)
    return notice
  }

  /** `Revert`: the keys go, the choice is kept, and a line says what stays, with a way back. */
  internal fun revert(project: Project, mac: Boolean): Notification {
    J3SettingsService.getInstance().change { it.copy(windowKeys = false, windowKeysSaid = true) }
    set(on = false)
    val notice = group().createNotification(windowKeysReverted(mac, stillBound(mac)), NotificationType.INFORMATION)
    notice.addAction(NotificationAction.createSimpleExpiring("Undo") {
      J3SettingsService.getInstance().change { it.copy(windowKeys = true) }
      set(on = true)
    })
    if (!project.isDisposed) notice.notify(project)
    return notice
  }
}
