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

  fun spike(): Path = home().resolve("spike")
}
