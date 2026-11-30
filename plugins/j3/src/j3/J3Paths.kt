package j3

import java.nio.file.Path

/** Locations of everything j3 keeps outside a repository. All of it lives under one home folder. */
object J3Paths {
  /** `~/.j3`, or the value of the `j3.home` system property when set (used by tests and dev runs). */
  fun home(): Path {
    val override = System.getProperty("j3.home")
    return if (override.isNullOrBlank()) Path.of(System.getProperty("user.home"), ".j3") else Path.of(override)
  }

  fun worktrees(): Path = home().resolve("worktrees")

  fun scratch(): Path = home().resolve("scratch")

  /** The folder of the single internal project that the j3 window is opened on. */
  fun workspace(): Path = home().resolve("workspace")

  fun threads(): Path = home().resolve("threads")

  /** The commands of cards on their way to the terminal that runs them: each in a file of its own, for a moment. */
  fun run(): Path = home().resolve("run")

  /** Downloaded agent adapters, one folder per agent and version. */
  fun agents(): Path = home().resolve("agents")
}
