package j3.ui

import j3.ui.kit.j3PluginFolder
import j3.ui.kit.stripCommentsAndStrings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.io.path.readText

class ThreadsControllerServiceTest {
  /** The name of the thread, without the name of the coroutine that the debug mode adds. */
  private fun threadName() = Thread.currentThread().name.substringBefore(" @")

  @Test
  fun `the thread list's controller is a project service`() {
    assertNotNull(ThreadsController::class.java.getAnnotation(com.intellij.openapi.components.Service::class.java))
  }

  @Test
  fun `a later build of the list runs on the given dispatcher, never on the calling thread, and publishes there`() {
    val io = Executors.newSingleThreadExecutor { Thread(it, "list-io") }
    val scope = CoroutineScope(SupervisorJob() + io.asCoroutineDispatcher())
    try {
      val built = CopyOnWriteArrayList<String>()
      val published = CopyOnWriteArrayList<Pair<Int, String>>()
      var n = 0
      val builds = ListBuilds(scope, io.asCoroutineDispatcher(), build = { built += threadName(); ++n }) { published += it to threadName() }
      val caller = threadName()
      runBlocking { builds.later().join(); builds.later().join() }
      assertEquals(listOf("list-io", "list-io"), built)
      assertEquals(listOf(1 to "list-io", 2 to "list-io"), published)
      assertTrue(caller !in built)
    }
    finally {
      scope.cancel()
      io.shutdown()
    }
  }

  @Test
  fun `group by project and show project do not build the list on the calling thread`() {
    val code = stripCommentsAndStrings(j3PluginFolder()!!.resolve("src/j3/ui/ThreadsToolWindowFactory.kt").readText())
    for (name in listOf("groupByProject", "showProject")) {
      val start = code.indexOf("fun $name(")
      assertTrue(start >= 0, name)
      val body = code.substring(start, code.indexOf("\n  }\n", start))
      assertTrue("refresh()" in body, "$name asks for a build: $body")
      assertTrue("rebuild()" !in body && "read()" !in body, "$name builds the list itself: $body")
    }
    // A refresh is a build off the calling thread.
    assertTrue(Regex("""private fun refresh\(\)[^\n]*= builds\.later\(\)""").containsMatchIn(code), "refresh is builds.later()")
  }

  @Test
  fun `the controller builds no list while it is made, and builds the first one off the UI thread`() {
    val code = stripCommentsAndStrings(j3PluginFolder()!!.resolve("src/j3/ui/ThreadsToolWindowFactory.kt").readText())
    assertTrue("MutableStateFlow(read())" !in code, "the first state is built where the service is made")
    assertTrue("MutableStateFlow(ThreadsPanelState(emptyList(), built = false))" in code)
    val init = code.substring(code.indexOf("  init {", code.indexOf("private val builds")))
    assertTrue(init.trimStart().removePrefix("init {").trimStart().startsWith("refresh()"), init.take(200))
  }
}
