package j3.git

import java.nio.file.Path

/**
 * Whether the checkout whose top is [workDir] holds changes that nothing committed: a changed, staged or new file.
 * Null when that is not known: the folder is not the top of a checkout, so git would answer for the repository
 * around it, or git did not say. Never "no" for a read that failed. Starts git: not for the UI thread.
 */
internal fun hasUncommitted(workDir: String): Boolean? = try {
  val top = showGit(workDir, "rev-parse", "--show-toplevel").takeIf { it.ok }?.output
  if (top == null || Path.of(top).toRealPath() != Path.of(workDir).toRealPath()) null
  else showGit(workDir, "status", "--porcelain", "--untracked-files=normal").takeIf { it.ok }?.output?.isNotBlank()
}
catch (_: Exception) {
  null
}
