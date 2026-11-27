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
 */
class NotifySettingsModel(private val read: () -> NotifySettings, private val write: (NotifySettings) -> Unit) {
  var edited: NotifySettings = read()

  val isModified: Boolean get() = edited != read()

  fun apply() {
    if (isModified) write(edited)
  }

  fun reset() {
    edited = read()
  }
}

/** The settings page "j3". */
internal class J3SettingsConfigurable : BoundConfigurable("j3") {
  private val model = J3SettingsService.getInstance().let { service -> NotifySettingsModel({ service.notify.value }, service::setNotify) }

  override fun createPanel(): DialogPanel = panel {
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

  // The checkboxes are bound to the model, and the model to what is stored.
  override fun isModified(): Boolean = super.isModified() || model.isModified

  override fun apply() {
    super.apply()
    model.apply()
  }

  override fun reset() {
    model.reset()
    super.reset()
  }
}
