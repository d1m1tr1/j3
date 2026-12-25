package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.logger
import j3.J3Paths
import j3.agents.AdapterService
import j3.agents.AgentDefinitions
import j3.settings.J3SettingsService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.nio.file.Files

private val LOG = logger<AdapterService>()

/**
 * `adapters [press <agent>|on|off|look|quit|thread <agent>|watch <seconds>]` (dev home only): the adapters of the app as they
 * stand (#111), after the press of a row's link, the switch, a look, or the start of a thread's session (no message is
 * sent). `watch` says each state as it comes. Its last line says the states and the folders on the disk.
 */
internal suspend fun adaptersDev(what: String): String {
  val fetches = AdapterService.getInstance().fetches
  val settings = J3SettingsService.getInstance()
  val said = ArrayList<String>()
  when (val name = what.substringBefore(' ')) {
    "press" -> fetches.press(what.substringAfter(' '))
    "on", "off" -> settings.change { it.copy(adapterFetch = name == "on") }
    "look" -> fetches.lookAgain()
    // As Quit of the menu does, with no question.
    "quit" -> withContext(Dispatchers.EDT) { com.intellij.openapi.application.ApplicationManager.getApplication().exit(true, true, false) }
    "watch" -> {
      val until = System.nanoTime() + (what.substringAfter(' ').toLongOrNull() ?: 10) * 1_000_000_000
      while (System.nanoTime() < until) {
        val now = "${fetches.states.value}"
        if (said.lastOrNull() != now) said += now
        delay(20)
      }
    }
    "thread" -> coroutineScope {
      val agent = AgentDefinitions.byId(what.substringAfter(' ')) ?: return@coroutineScope
      val folder = withContext(Dispatchers.IO) { Files.createTempDirectory(Files.createDirectories(J3Paths.home()), "dev-adapters") }
      val scope = CoroutineScope(coroutineContext + SupervisorJob())
      val connection = agent.connect(scope)
      try {
        said += runCatching { connection.start(folder, null) { said += "status: $it" } }.fold({ "session opened, models=${it.models.size}" }, { "failed: ${it.message}" })
      }
      finally {
        connection.close()
        scope.cancel()
        withContext(Dispatchers.IO) { folder.toFile().deleteRecursively() }
      }
    }
  }
  delay(300)
  LOG.info("j3 dev adapters $what: $said")
  val folders = withContext(Dispatchers.IO) {
    if (!Files.isDirectory(J3Paths.agents())) emptyList() else Files.walk(J3Paths.agents(), 2).use { all -> all.map { "${J3Paths.agents().relativize(it)}" }.filter { '/' in it }.sorted().toList() }
  }
  return "states=${fetches.states.value} switch=${settings.values.value.adapterFetch} folders=$folders"
}
