package j3

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import java.util.concurrent.atomic.AtomicBoolean

private val LOG = logger<J3Startup>()
private val logged = AtomicBoolean(false)

/** Marks in the log that the j3 plugin is present in this app. Logged once per app start, not once per project. */
internal class J3Startup : ProjectActivity {
  override suspend fun execute(project: Project) {
    if (logged.compareAndSet(false, true)) {
      LOG.info("j3 plugin loaded")
      // Threads the user asked to go on at reset are watched from the start of the app, not from their tab.
      j3.usage.ContinueAtResetService.getInstance()
    }
  }
}
