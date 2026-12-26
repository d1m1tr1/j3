package j3.talk

import j3.form
import j3.git.GitUnavailable
import j3.git.gitTurn
import j3.git.isBranchName
import j3.git.showGit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

internal data class WorkCheckout(val root: String, val branch: String?, val revision: String?)

private val checkoutRevision = Regex("[0-9a-f]{40}|[0-9a-f]{64}")

/** Read the current checkout off the UI thread. A plain folder has no branch or revision. */
internal fun workCheckout(workDir: String): WorkCheckout? {
  val root = try {
    Path.of(workDir).takeIf { it.isAbsolute }?.toRealPath()?.takeIf { Files.isDirectory(it) } ?: return null
  }
  catch (_: InvalidPathException) {
    return null
  }
  catch (_: IOException) {
    return null
  }
  val folder = root.form()
  val plain = WorkCheckout(folder, null, null)
  val git = root.resolve(".git")
  if (!Files.isDirectory(git, NOFOLLOW_LINKS) && !Files.isRegularFile(git, NOFOLLOW_LINKS)) return plain
  return runBlocking {
    withTimeoutOrNull(3_000L) {
      runInterruptible(Dispatchers.IO) { readCheckout(folder) }
    }
  } ?: plain
}

private fun readCheckout(folder: String): WorkCheckout? = try {
  gitTurn(folder) { turn ->
    if (!turn.isRepository) return@gitTurn null
    fun read(vararg args: String) = showGit(folder, *args, turn = turn, maxOutputBytes = 4096).takeIf { it.ok }?.output
    fun branch() = read("symbolic-ref", "-q", "HEAD")?.takeIf { it.startsWith("refs/heads/") }
      ?.removePrefix("refs/heads/")?.takeIf(::isBranchName)

    val current = branch()
    val head = read("rev-parse", "--verify", "HEAD")?.takeIf { checkoutRevision.matches(it) }
    if (current == branch()) WorkCheckout(folder, current, head) else null
  }
}
catch (_: GitUnavailable) {
  null
}
