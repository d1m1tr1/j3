package j3.settings

import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.panel

/** One checkbox of the notification settings. */
class NotifyChoice(val label: String, val get: (NotifySettings) -> Boolean, val set: (NotifySettings, Boolean) -> NotifySettings)

/** The checkboxes under "Notify me when a thread", then the two about how. */
val NOTIFY_CHOICES: List<NotifyChoice> = listOf(
  NotifyChoice("Needs an approval or asks a question", { it.approval }, { s, on -> s.copy(approval = on) }),
  NotifyChoice("Finishes", { it.finished }, { s, on -> s.copy(finished = on) }),
  NotifyChoice("Fails", { it.failed }, { s, on -> s.copy(failed = on) }),
  NotifyChoice("Reaches a usage limit", { it.limited }, { s, on -> s.copy(limited = on) }),
  NotifyChoice("Play a sound", { it.sound }, { s, on -> s.copy(sound = on) }),
  NotifyChoice("Also for the thread in front while j3 is active", { it.whileActive }, { s, on -> s.copy(whileActive = on) }),
)

/** How many of [NOTIFY_CHOICES] say which events are told. The rest say how. */
private const val EVENT_CHOICES = 4

/**
 * What the settings page shows and edits. Nothing is stored until [apply].
 * [read] gives the stored settings and [write] stores them.
 *
 * A change is a difference from what the page showed, not from what is stored now. The settings file can be read
 * after the page opened, and a page that still shows the defaults must not write them over the file.
 */
class NotifySettingsModel(private val read: () -> NotifySettings, private val ready: () -> Boolean = { true }, private val write: (NotifySettings) -> Unit) {
  /** What the page showed before the user changed anything. */
  private var shown: NotifySettings = read()

  private var held: NotifySettings = shown

  /**
   * What the page holds now. No change is taken before the settings were read ([ready]): the page then shows the
   * defaults, and a change to them would be written over what the file holds.
   */
  var edited: NotifySettings
    get() = held
    set(value) {
      if (ready()) held = value
    }

  val isModified: Boolean get() = held != shown

  fun apply() {
    if (isModified) write(held)
    shown = held
  }

  fun reset() {
    shown = read()
    held = shown
  }

  /** Takes what is stored now, unless the user changed something on the page. True when the page changed. */
  fun follow(): Boolean {
    if (isModified) return false
    val stored = read()
    if (stored == shown) return false
    shown = stored
    held = stored
    return true
  }
}

/** The page "Notifications". */
internal class J3SettingsConfigurable : BoundConfigurable(SettingsPage.NOTIFICATIONS.title), com.intellij.openapi.options.SearchableConfigurable {
  override fun getId(): String = SettingsPage.NOTIFICATIONS.id

  private val service = J3SettingsService.getInstance()
  // No change is taken before the settings were read: it would be a change to the defaults.
  private val model = NotifySettingsModel({ service.notify.value }, { service.isLoaded }, service::setNotify)

  /** The page is open. Only used on the UI thread. */
  private var watching = false

  /** The page as it is shown now. Only used on the UI thread. */
  private var page: DialogPanel? = null

  override fun createPanel(): DialogPanel {
    val panel = build()
    page = panel
    // The file may be read after the page opened. Until then the page cannot be changed: it shows the defaults.
    // After that it shows what was read.
    if (!service.isLoaded) com.intellij.util.ui.UIUtil.setEnabledRecursively(panel, false)
    if (!watching) {
      watching = true
      service.whenLoaded {
        if (watching) {
          page?.let { com.intellij.util.ui.UIUtil.setEnabledRecursively(it, true) }
          if (model.follow()) super<BoundConfigurable>.reset()
        }
      }
    }
    return panel
  }

  private fun build(): DialogPanel = panel {
    fun com.intellij.ui.dsl.builder.Panel.choice(choice: NotifyChoice) = row {
      checkBox(choice.label).bindSelected({ choice.get(model.edited) }, { model.edited = choice.set(model.edited, it) })
    }
    group("Notify me when a thread") {
      for (choice in NOTIFY_CHOICES.take(EVENT_CHOICES)) choice(choice)
    }
    group("Notifications") {
      for (choice in NOTIFY_CHOICES.drop(EVENT_CHOICES)) choice(choice)
    }
  }

  override fun disposeUIResources() {
    watching = false
    page = null
    super<BoundConfigurable>.disposeUIResources()
  }

  // The checkboxes are bound to the model, and the model to what is stored.
  override fun isModified(): Boolean = super<BoundConfigurable>.isModified() || model.isModified

  override fun apply() {
    super<BoundConfigurable>.apply()
    model.apply()
  }

  override fun reset() {
    model.reset()
    super<BoundConfigurable>.reset()
  }
}
