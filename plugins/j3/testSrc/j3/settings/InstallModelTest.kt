package j3.settings

import j3.agents.InstallOffer
import j3.agents.MAKER_COMMANDS
import j3.agents.MakerWay
import j3.agents.NotOffered
import j3.agents.ToolsHere
import j3.agents.agentTest
import j3.agents.installOffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/** What the window Install shows, step by step (#90, Task 11c). Nothing is run. */
class InstallModelTest {
  private class Window(scope: CoroutineScope, last: Boolean = false, before: InstallOf? = null, val agentId: String = "claude") {
    @Volatile var tools = ToolsHere("mac", curl = true, shells = setOf("bash", "sh"), brew = true, npm = true, node = 24)
    val runs = MutableStateFlow(if (before == null) emptyMap() else mapOf(agentId to before))
    val started = CopyOnWriteArrayList<ShownCommand>()
    @Volatile var answer: suspend (ShownCommand) -> InstallStart = { InstallStart.STARTED }
    val model = InstallModel(scope, agentId, { _ -> installOffer(agentId, tools) }, { started += it; answer(it) }, runs, last)
    fun says(number: Long, run: InstallRun) { runs.value += agentId to InstallOf(number, run, MAKER_COMMANDS.getValue(agentId).first()) }
    suspend fun choose() = model.shown.first { it is InstallShown.Choose && !it.pressed } as InstallShown.Choose
  }

  @Test
  fun `the first way is picked, another one has its own command, and one press runs what is shown`() = agentTest { scope ->
    val window = Window(scope)
    assertEquals(MakerWay.INSTALLER, window.choose().command.way)
    window.model.pick(2)
    assertEquals("npm install -g @anthropic-ai/claude-code@latest", window.choose().command.command)
    val answer = CompletableDeferred<InstallStart>()
    window.answer = { answer.await() }
    window.model.run()
    window.model.run()
    assertTrue((window.model.shown.value as InstallShown.Choose).pressed)
    // Not while Run has no answer yet.
    window.model.pick(0)
    assertEquals(MakerWay.NPM, (window.model.shown.value as InstallShown.Choose).command.way)
    window.says(1, InstallRun.Running(true))
    answer.complete(InstallStart.STARTED)
    window.model.shown.first { it is InstallShown.Ran }
    assertEquals(listOf("npm install -g @anthropic-ai/claude-code@latest"), window.started.map { it.command.command })
  }

  @Test
  fun `a command that was shown before another way was picked cannot run`() = agentTest { scope ->
    val window = Window(scope)
    window.choose()
    window.answer = { InstallStart.IN_USE }
    window.model.run()
    window.model.shown.first { (it as? InstallShown.Choose)?.refused != null }
    val first = window.started.single()
    window.model.pick(1)
    assertEquals(false, first.use())
    window.model.run()
    while (window.started.size < 2) delay(5)
    assertEquals(MakerWay.HOMEBREW, window.started.last().command.way)
  }

  @Test
  fun `a press that did not begin says why, and the next one is a new press`() = agentTest { scope ->
    val window = Window(scope)
    for (refused in listOf(InstallStart.IN_USE, InstallStart.CHANGING)) {
      window.choose()
      window.answer = { refused }
      window.model.run()
      window.model.shown.first { (it as? InstallShown.Choose)?.refused == refused }
    }
    assertEquals(2, window.started.toSet().size)
    // Its tool is gone: the ways are looked at again.
    window.tools = window.tools.copy(curl = false)
    window.answer = { InstallStart.NOT_OFFERED }
    window.model.run()
    val now = window.model.shown.first { (it as? InstallShown.Choose)?.ways?.offered?.size == 2 } as InstallShown.Choose
    assertEquals(listOf(NotOffered.Missing("curl")), now.ways.left.map { it.second })
    assertEquals(null, now.refused)
  }

  @Test
  fun `the window goes on with the install, and Try again shows the ways and runs nothing`() = agentTest { scope ->
    val window = Window(scope)
    window.choose()
    window.answer = { window.says(1, InstallRun.Running(true)); InstallStart.STARTED }
    window.model.run()
    window.model.shown.first { it is InstallShown.Ran }
    window.says(1, InstallRun.NotThere(1))
    window.model.shown.first { (it as? InstallShown.Ran)?.install?.run == InstallRun.NotThere(1) }
    window.model.look()
    window.choose()
    assertEquals(1, window.started.size)
    // The end of the one before is not shown again.
    window.says(1, InstallRun.NotThere(2))
    delay(50)
    assertTrue(window.model.shown.value is InstallShown.Choose)
  }

  @Test
  fun `one that was there already, and one that ended before anybody looked, are shown`() = agentTest { scope ->
    val window = Window(scope)
    window.choose()
    window.answer = { window.says(7, InstallRun.Installed("2.1.357", false, true, null, ran = false)); InstallStart.THERE_ALREADY }
    window.model.run()
    val shown = window.model.shown.first { it is InstallShown.Ran } as InstallShown.Ran
    assertEquals(7, shown.install.number)
  }

  @Test
  fun `a window that opens while the install runs shows it, and after its end only when it is asked for`() = agentTest { scope ->
    val running = InstallOf(3, InstallRun.Running(false))
    assertEquals(InstallShown.Ran(running), Window(scope, before = running).model.shown.value)
    val ended = InstallOf(3, InstallRun.NotThere(1))
    assertEquals(InstallShown.Ran(ended), Window(scope, last = true, before = ended).model.shown.value)
    Window(scope, before = ended).choose()
    // Another window began one.
    val window = Window(scope)
    window.choose()
    window.says(4, InstallRun.Running(true))
    window.model.shown.first { it is InstallShown.Ran }
  }

  @Test
  fun `no tool for any way, and Look again finds one that was installed meanwhile`() = agentTest { scope ->
    val window = Window(scope, agentId = "gemini")
    window.choose()
    window.tools = window.tools.copy(npm = false, brew = false, node = null)
    window.model.look()
    window.model.shown.first { it is InstallShown.NoTools }
    window.tools = window.tools.copy(brew = true)
    window.model.look()
    assertEquals(listOf(MakerWay.HOMEBREW), window.choose().ways.offered.map { it.way })
    window.tools = window.tools.copy(system = "windows")
    window.model.look()
    assertEquals(InstallShown.PageOnly, window.model.shown.first { it == InstallShown.PageOnly })
    assertTrue(InstallOffer.PageOnly == installOffer("gemini", window.tools))
  }

  @Test
  fun `a press of Run is taken at once, also when the window is gone in the same moment`() {
    val queued = ArrayDeque<Runnable>()
    val ui = object : kotlinx.coroutines.CoroutineDispatcher() {
      override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { queued += block }
    }
    val scope = CoroutineScope(ui + kotlinx.coroutines.Job())
    val window = Window(scope)
    while (queued.isNotEmpty()) queued.removeFirst().run()
    window.model.run()
    assertEquals(1, window.started.size)
    scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
  }

  @Test
  fun `a terminal that cannot be made is said, and Run can be pressed again`() = agentTest { scope ->
    val window = Window(scope)
    window.choose()
    window.answer = { InstallStart.NO_TERMINAL }
    window.model.run()
    window.model.shown.first { (it as? InstallShown.Choose)?.refused == InstallStart.NO_TERMINAL }
    window.answer = { window.says(1, InstallRun.Running(true)); InstallStart.STARTED }
    window.model.run()
    window.model.shown.first { it is InstallShown.Ran }
    assertEquals(2, window.started.toSet().size)
  }

  @Test
  fun `a window that shows the end of an install goes on with the next one`() = agentTest { scope ->
    val window = Window(scope, last = true, before = InstallOf(1, InstallRun.NotThere(1)))
    window.says(2, InstallRun.Running(true))
    window.model.shown.first { (it as? InstallShown.Ran)?.install?.number == 2L }
    window.says(2, InstallRun.Installed("2.1.357", false, true, 0))
    window.model.shown.first { (it as? InstallShown.Ran)?.install?.run is InstallRun.Installed }
  }

  @Test
  fun `a window that shows the end of an install shows that of the next one, also when nobody saw it run`() = agentTest { scope ->
    val window = Window(scope, last = true, before = InstallOf(1, InstallRun.NotThere(1)))
    window.says(2, InstallRun.Installed("2.1.357", false, true, null, ran = false))
    window.model.shown.first { (it as? InstallShown.Ran)?.install?.number == 2L }
    // What an older one says later is of the past.
    window.says(1, InstallRun.NotThere(3))
    delay(50)
    assertEquals(2L, (window.model.shown.value as InstallShown.Ran).install.number)
  }
}
