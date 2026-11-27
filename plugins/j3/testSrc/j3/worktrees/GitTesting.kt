package j3.worktrees

import java.nio.file.Files
import java.nio.file.Path

/**
 * Runs git in [dir] with a fixed identity and returns its output, failing the test on a non-zero exit.
 *
 * The command never looks for a repository above [dir]: a test folder lies inside the platform checkout, and a
 * command in a folder that lost its `.git` would act on that checkout. A folder that is a repository is named to git
 * as the one to use.
 */
fun git(dir: Path, vararg args: String): String {
  val real = dir.toRealPath()
  val dotGit = real.resolve(".git")
  // `clone` and `init` make a repository of their own: naming one for them would send them to the wrong place.
  val pin = if (Files.exists(dotGit) && args.firstOrNull() !in setOf("clone", "init")) listOf("--git-dir=$dotGit", "--work-tree=$real") else emptyList()
  val command = listOf("git") + pin + listOf("-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false") + args
  val builder = ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true)
  real.parent?.let { builder.environment()["GIT_CEILING_DIRECTORIES"] = it.toString() }
  // Nothing of the configuration of whoever runs the tests: it can name hooks and programs.
  builder.environment()["GIT_CONFIG_GLOBAL"] = "/dev/null"
  builder.environment()["GIT_CONFIG_NOSYSTEM"] = "1"
  val process = builder.start()
  val output = process.inputStream.bufferedReader().readText().trim()
  check(process.waitFor() == 0) { "git ${args.joinToString(" ")} failed: $output" }
  return output
}

/** A new repository on branch `main` with one committed file. */
fun gitRepo(dir: Path): Path {
  Files.createDirectories(dir)
  git(dir, "init", "-q", "-b", "main")
  Files.writeString(dir.resolve("README.md"), "hello\n")
  git(dir, "add", "-A")
  git(dir, "commit", "-q", "-m", "initial")
  return dir
}
