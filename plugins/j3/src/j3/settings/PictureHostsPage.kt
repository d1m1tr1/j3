package j3.settings

import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.ui.dsl.builder.panel
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JPanel

/** One remembered host on Settings › Appearance: the project's name and folder, and the host. */
data class HostRow(val projectName: String, val project: String, val host: String)

/** The remembered hosts of [all] as rows: by the project's name, then by host. */
fun hostRows(all: Map<String, List<String>>): List<HostRow> =
  all.flatMap { (project, hosts) -> hosts.map { HostRow(project.trimEnd('/').substringAfterLast('/').ifEmpty { project }, project, it) } }
    .sortedWith(compareBy({ it.projectName.lowercase() }, { it.project }, { it.host }))

/** The words over the list of remembered hosts, and in place of it when there are none. */
const val HOSTS_HINT = "Pictures from these hosts load without asking, in the threads of their project. Any other picture from the web waits for Load."
const val NO_HOSTS = "No host is remembered. Always from <host> under a picture adds one."

/**
 * Settings › Appearance: the platform's page, and under it the hosts whose pictures load without asking
 * ([j3.ui.chat.PictureHosts]), each with Remove. Remove takes effect at once.
 */
internal class J3AppearanceConfigurable(private val platform: Configurable) : SearchableConfigurable {
  private val hosts = j3.ui.chat.PictureHosts.shared
  private val list = JPanel(BorderLayout())

  override fun getId(): String = SettingsPage.APPEARANCE.id
  override fun getDisplayName(): String = platform.displayName

  override fun createComponent(): JComponent {
    val page = JPanel(BorderLayout())
    platform.createComponent()?.let { page.add(it, BorderLayout.CENTER) }
    page.add(list, BorderLayout.SOUTH)
    com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
      val all = hosts.all()
      com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater({ fill(hostRows(all)) }, com.intellij.openapi.application.ModalityState.any())
    }
    return page
  }

  /** Puts [rows] in the list, each with its icon, host, project and Remove. */
  private fun fill(rows: List<HostRow>) {
    list.removeAll()
    list.add(panel {
      group("Pictures from the web") {
        row { comment(if (rows.isEmpty()) NO_HOSTS else HOSTS_HINT) }
        for (row in rows) row {
          icon(j3.ui.MenuIcons.of("picture"))
          label(row.host)
          comment(row.projectName)
          link("Remove") {
            com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
              hosts.forget(row.project, row.host)
              val all = hosts.all()
              com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater({ fill(hostRows(all)) }, com.intellij.openapi.application.ModalityState.any())
            }
          }
        }
      }
    }, BorderLayout.CENTER)
    list.revalidate()
    list.repaint()
  }

  override fun isModified(): Boolean = platform.isModified
  override fun apply() = platform.apply()
  override fun reset() = platform.reset()
  override fun disposeUIResources() = platform.disposeUIResources()
}
