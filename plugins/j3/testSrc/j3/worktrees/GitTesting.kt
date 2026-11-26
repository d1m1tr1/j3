package j3.worktrees

import java.nio.file.Files
import java.nio.file.Path

/** Runs git in [dir] with a fixed identity and returns its output, failing the test on a non-zero exit. */
fun git(dir: Path, vararg args: String): String {
  val command = listOf("git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false") + args
  val process = ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).start()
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
