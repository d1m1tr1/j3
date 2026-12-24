package j3.settings

import j3.agents.InstallOffer
import j3.agents.MakerCommand
import j3.agents.NotOffered
import j3.agents.Ways
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** What the window Install shows. */
internal sealed interface InstallShown {
  /** j3 looks for the tools of the ways. */
  data object Looking : InstallShown

  /** The ways that can be run, with the picked one. [refused]: why the last press of Run did not begin. [pressed]: Run was pressed, and has no answer yet. */
  data class Choose(val ways: Ways, val at: Int, val refused: InstallStart? = null, val pressed: Boolean = false) : InstallShown {
    val command: MakerCommand get() = ways.offered[at]
  }

  /** No way can be run here now. */
  data class NoTools(val left: List<Pair<MakerCommand, NotOffered>>) : InstallShown

  /** j3 knows no command for this computer. */
  data object PageOnly : InstallShown

  /** The command runs, or has ended. */
  data class Ran(val install: InstallOf) : InstallShown
}

/**
 * The window Install of the agent [agentId], without a window. It begins with the install that runs, or with the last one
 * when [last] says so, else with the ways. [offer] looks what can be offered now, [start] runs what was shown, and [runs]
 * are the installs of all agents. It ends with its window; an install that began goes on.
 */
internal class InstallModel(
  private val scope: CoroutineScope, private val agentId: String, private val offer: suspend (again: Boolean) -> InstallOffer,
  private val start: suspend (ShownCommand) -> InstallStart, private val runs: StateFlow<Map<String, InstallOf>>, last: Boolean = false,
) {
  private val _shown = MutableStateFlow<InstallShown>(InstallShown.Looking)
  val shown: StateFlow<InstallShown> = _shown

  /** What Run would run: made for one press. Guarded by this. */
  private var command: ShownCommand? = null

  /** The install that the window shows. Guarded by this. */
  private var follows: Long? = null

  init {
    val now = runs.value[agentId]
    if (now != null && (now.run.isOpen || last)) follow(now) else look(again = false)
    scope.launch { runs.collect { all -> all[agentId]?.let(::changed) } }
  }

  /** Looks for the tools, [again] also in folders that are new on the PATH, and shows the ways. */
  fun look(again: Boolean = true) {
    synchronized(this) {
      follows = null
      command?.void()
      command = null
      _shown.value = InstallShown.Looking
    }
    scope.launch {
      val found = offer(again)
      synchronized(this@InstallModel) {
        // Another window began an install meanwhile, or it was looked again.
        if (_shown.value != InstallShown.Looking) return@launch
        when (found) {
          is InstallOffer.Can -> choose(found.ways, 0)
          is InstallOffer.ToolsMissing -> _shown.value = InstallShown.NoTools(found.left)
          InstallOffer.PageOnly, InstallOffer.Nothing -> _shown.value = InstallShown.PageOnly
        }
      }
    }
  }

  /** Another way: its command is shown, and the one before cannot run any more. Nothing while Run has no answer. */
  @Synchronized
  fun pick(at: Int) {
    val now = _shown.value as? InstallShown.Choose ?: return
    if (now.pressed || at == now.at || at !in now.ways.offered.indices) return
    choose(now.ways, at)
  }

  /** `Run`: starts the command on show, once. */
  fun run() {
    val pressed = synchronized(this) {
      val now = _shown.value as? InstallShown.Choose ?: return
      if (now.pressed) return
      _shown.value = now.copy(pressed = true, refused = null)
      command ?: return
    }
    // Taken before this returns: a window that closes in the same moment does not take the press back.
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      val answer = start(pressed)
      when (answer) {
        InstallStart.STARTED, InstallStart.THERE_ALREADY -> synchronized(this@InstallModel) { runs.value[agentId]?.let(::follow) }
        InstallStart.IN_USE, InstallStart.CHANGING, InstallStart.NO_TERMINAL -> synchronized(this@InstallModel) { (_shown.value as? InstallShown.Choose)?.let { choose(it.ways, it.at, answer) } }
        // A tool of its way is gone since.
        InstallStart.NOT_OFFERED -> look()
      }
    }
  }

  private fun choose(ways: Ways, at: Int, refused: InstallStart? = null) {
    command?.void()
    val shown = InstallShown.Choose(ways, at, refused)
    command = ShownCommand(agentId, shown.command)
    _shown.value = shown
  }

  /** An install of the agent moved: the one that is shown, a later one in place of it, or one that runs while the ways are shown. */
  @Synchronized
  private fun changed(install: InstallOf) {
    if (install.run.isOpen || follows?.let { install.number >= it } == true) follow(install)
  }

  private fun follow(install: InstallOf) {
    follows = install.number
    _shown.value = InstallShown.Ran(install)
  }
}
