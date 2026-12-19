package j3.setup

import java.nio.file.Path

/**
 * Where the agents' own folders are looked for: the user's home. In a dev run, which has a home of its own for j3
 * ([j3Home] is set), a folder of fixtures in that home instead: a dev run never reads the user's real setup.
 */
fun setupHome(j3Home: String?, userHome: String): Path = if (j3Home.isNullOrBlank()) Path.of(userHome) else Path.of(j3Home, "dev-setup", "home")

/** For dev runs alone: the agent and the work folder whose setup is shown for every thread, so that the block can be looked at with fixtures. */
@Volatile
internal var devSetup: Pair<String, Path>? = null

/**
 * The groups of "Agent setup" for a thread of the agent [agentId] that works in [folder], with [commands], what
 * the agent announced. Reads the disk, within the readers' budget: not for the UI thread. A folder that cannot be
 * read gives what could be read, and never fails.
 */
fun readSetupView(agentId: String, folder: String, commands: List<j3.agents.AgentCommand>): List<SetupGroupView> {
  val j3Home = System.getProperty("j3.home")
  val dev = devSetup?.takeIf { !j3Home.isNullOrBlank() }
  val reader = setupReaderFor(dev?.first ?: agentId)
  val setup = try {
    reader?.read(setupHome(j3Home, System.getProperty("user.home")), dev?.second ?: Path.of(folder))
  }
  catch (_: Exception) {
    // Said by its kind alone elsewhere; nothing of a file is in a message.
    null
  }
  return announcedSetup(setup, commands)
}
