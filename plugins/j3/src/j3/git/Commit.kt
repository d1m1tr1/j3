package j3.git

import j3.changes.ThreadChanges
import j3.worktrees.WorktreeManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.file.Files
import java.nio.file.Path

/**
 * The files a commit of j3 takes: the listed files that have something uncommitted. [tracked] are the paths git
 * knows, a deleted file among them. [untracked] are new to git. [refusal] says why nothing is committed from the list.
 */
data class CommitSelection(val tracked: List<String>, val untracked: List<String>, val refusal: String?) {
  val paths: List<String> get() = tracked + untracked
}

/** What [commitSelection] says for a list that is cut off. */
const val CUT_OFF_REFUSAL = "The list is cut off, so j3 does not commit from it. Commit in a terminal."

/**
 * The selection for the list [changes] of the scope in front. The user commits what the list shows: a file with
 * nothing uncommitted is not in it, and a hidden junk file is not listed. A list that is cut off gives no
 * selection: the user cannot see what would go in.
 */
fun commitSelection(changes: ThreadChanges?): CommitSelection {
  if (changes == null || changes.problem != null) return CommitSelection(emptyList(), emptyList(), null)
  if (changes.notListed > 0) return CommitSelection(emptyList(), emptyList(), CUT_OFF_REFUSAL)
  val open = changes.files.filter { !it.committed }
  return CommitSelection(open.filter { !it.untracked }.map { it.path }, open.filter { it.untracked }.map { it.path }, null)
}

/**
 * Why the last commit is not amended; null when it is. [head] is the commit the folder is at and [base] the commit
 * the thread started from. [madeHere] says [head] came after [base]. [onRemote] says a branch of a remote has
 * [head]: to amend it then needs a forced push.
 */
fun amendRefusal(head: String?, base: String?, madeHere: Boolean, onRemote: Boolean): String? = when {
  head == null -> "There is no commit to amend."
  base == null || head == base || !madeHere -> "The last commit was not made in this thread, so j3 does not amend it."
  onRemote -> "The last commit is already on a remote, so j3 does not amend it."
  else -> null
}

/** How a commit ended. */
sealed interface CommitResult {
  /** [id] is the new commit as its first 7 characters. [files] is how many paths went in. */
  data class Done(val id: String, val branch: String, val files: Int, val amended: Boolean = false) : CommitResult
  data class Refused(val reason: String) : CommitResult
}

/** What an amend says when the folder is at another commit than the one that was to be amended. */
const val HEAD_MOVED = "The last commit is another one now, so j3 did not amend it."

private const val NOTHING_TO_COMMIT = "Nothing to commit: the listed files have no uncommitted change any more."

/**
 * Why a commit did not happen, in words; null when it did. [output] is what git and its hooks printed. An address
 * in the words is shown without credentials.
 */
fun commitResult(exitCode: Int, output: String, timedOut: Boolean, stopped: Boolean): String? {
  if (stopped) return "Stopped. Nothing was committed."
  if (timedOut) return "The commit did not finish in 10 minutes and was stopped. A hook may be waiting for input."
  if (exitCode == 0) return null
  // The sentences of git are looked for in all of it. What is shown is its last lines alone.
  val text = output
  return when {
    "nothing to commit" in text || "no changes added to commit" in text || "nothing added to commit" in text -> NOTHING_TO_COMMIT
    "Please tell me who you are" in text || "empty ident name" in text || "unable to auto-detect email address" in text || "auto-detection is disabled" in text ->
      "git does not know your name and email. Set user.name and user.email with git config in a terminal, then commit again. j3 does not set them."
    "failed to sign the data" in text || "incorrect passphrase" in text || "gpg: signing failed" in text || "Couldn't sign message" in text ->
      "git could not sign the commit. Unlock your signing key in a terminal, then commit again."
    "index.lock" in text -> "Another git command is running in this folder. Try again when it ends."
    "unmerged files" in text || "unresolved conflict" in text -> "Some files have merge conflicts. Resolve them first."
    else -> {
      val last = lastLines(text)
      if (last.isEmpty()) "The commit was refused. git or a hook said nothing." else "The commit was refused. git or a hook said:\n" + last.joinToString("\n")
    }
  }
}

private val AUTHORIZATION = Regex("(?i)\\b(authorization\\b\\s*[:=]?)\\s*\\S.*")

/** A bearer token wherever it stands: `Bearer abc.def`. */
private val BEARER = Regex("(?i)\\b(bearer)\\s+[A-Za-z0-9._~+/=-]+")

/** A name with `=`: `API_TOKEN=…`, anywhere in a line. */
private val ASSIGNED_SECRET = Regex("(?i)\\b([A-Za-z0-9_.-]{0,40}(?:token|secret|password|passwd|api[_-]?key|credential)[A-Za-z0-9_.-]{0,40})\\s*=\\s*\\S.*")

/** A name with `:` at the start of a line: `password: …`. A tool that says `Unexpected token: …` in the middle of a line names no secret. */
private val LABELLED_SECRET = Regex("(?i)^(\\s*(?:export\\s+)?[A-Za-z0-9_.-]{0,40}(?:token|secret|password|passwd|api[_-]?key|credential)[A-Za-z0-9_.-]{0,40})\\s*:\\s*\\S.*")

/** The value of an option with such a name: `--token abc`, `--password 'a b'`. The next option is no value, and the rest of the line stays. `--password-stdin` takes no value, and `--max-tokens 4096` is a count. */
internal val OPTION_SECRET = Regex(
  "(?i)(?<!\\S)(?!\\S{0,80}-stdin\\s|--?(?:max|min|num|n)(?:[-_](?:input|output|new|prompt|completion|context|total|thinking|reasoning)){0,3}[-_]tokens\\s+\\d+(?!\\S))(--?[A-Za-z0-9_.-]{0,40}(?:token|secret|password|passwd|api[_-]?key|credential)[A-Za-z0-9_.-]{0,40})\\s+(?!-)" +
  "(?:\"(?:\\\\.|[^\"\\\\])*+\"?|'[^']*+'?|\\\\.|[^\\s\"'\\\\]|\\\\$)++"
)

/** The most characters of one line of git or a hook that j3 shows. */
private const val SHOWN_LINE = 300

/** The most characters of one line that are looked at for secrets. What comes after them is never shown. */
private const val LOOKED_AT = 4_000

/** The most lines of git or a hook that j3 shows. */
private const val SHOWN_LINES = 5

/**
 * One line of what git or a hook printed, as j3 shows it. An address is shown without credentials
 * ([withoutSecrets]). What follows `Authorization:`, and the value of anything named like a token, a secret, a
 * password or a key, is left out to the end of the line. A hook can print anything: this takes out what looks like
 * a secret, and no more.
 *
 * Secrets are taken out first, and the line is cut to its length after that: a cut never leaves a part of a secret
 * that the patterns no longer know. Of a very long line only whole words of its start are looked at.
 */
internal fun shownLine(line: String): String {
  var cut = false
  var looked = line
  if (looked.length > LOOKED_AT) {
    cut = true
    // Back to the last whole word: a word that is cut can be the start of a secret.
    val whole = looked.take(LOOKED_AT)
    looked = whole.take(maxOf(whole.indexOfLast { it.isWhitespace() }, 0))
  }
  var shown = maskedLine(looked)
  if (shown.length > SHOWN_LINE) {
    cut = true
    // Not in the middle of a character that takes two places.
    shown = shown.take(if (shown[SHOWN_LINE - 1].isHighSurrogate()) SHOWN_LINE - 1 else SHOWN_LINE)
  }
  return if (cut && !shown.endsWith("…")) "$shown…" else shown
}

/**
 * One line with what looks like a secret taken out, as [shownLine] takes it out, and nothing cut: an address without
 * credentials, nothing after `Authorization:` or a bearer token, and no value of anything named like a token, a
 * secret, a password or a key. For text that is kept whole, as a generated commit message.
 */
internal fun maskedLine(line: String): String = maskedWords(withoutSecrets(line))

/**
 * [maskedLine] for prose and code: the same secrets go, and an address loses only its credentials. A `?` or a `#`
 * stays, so a question, an issue number or a query keeps its words. A named secret in a query still goes. [hides] can
 * keep the value behind a name that says too little of it.
 */
internal fun maskedProse(line: String, hides: (name: String, value: String) -> Boolean = { _, _ -> true }): String = maskedWords(line.replace(ADDRESS_CREDENTIALS, "://…@"), hides)

internal val ADDRESS_CREDENTIALS = Regex("://[^/\\s]+@")

private val BEARER_PROSE_WORDS = setOf(
  "token", "tokens", "auth", "authentication", "authorization", "header", "headers",
  "scheme", "flow", "format", "string", "prefix", "value", "values", "check",
  "of", "is", "in", "for", "with", "from", "to", "the", "a", "an", "and", "or",
  "not", "must", "should", "can", "will", "are", "was", "were", "has", "have", "no", "as", "by", "on", "at",
)

internal fun looksLikeBearerToken(value: String): Boolean {
  val bare = value.trim().trim('"', '\'', ',', ';')
  if (bare.isEmpty()) return false
  return bare.lowercase() !in BEARER_PROSE_WORDS
}

private fun maskedWords(line: String, hides: (name: String, value: String) -> Boolean = { _, _ -> true }): String {
  val options = OPTION_SECRET.replace(line) { "${it.groupValues[1]} …" }
  val auth = AUTHORIZATION.replace(options) { "${it.groupValues[1].trimEnd()} …" }
  val plain = BEARER.replace(auth) { match ->
    val value = match.value.substring(match.groupValues[1].length).trimStart()
    if (looksLikeBearerToken(value)) "${match.groupValues[1]} …" else match.value
  }
  fun masked(found: MatchResult, sign: Char, shown: String): String {
    val name = found.groupValues[1]
    val value = found.value.substring(name.length).trimStart().removePrefix("$sign")
    return if (hides(name.trimEnd(), value)) shown else found.value
  }
  return LABELLED_SECRET.replace(ASSIGNED_SECRET.replace(plain) { masked(it, '=', "${it.groupValues[1]}=…") }) { masked(it, ':', "${it.groupValues[1].trimEnd()}: …") }
}

/** The last lines of [output] that say something, each as j3 shows it ([shownLine]). Only these lines are looked at: the rest costs nothing. */
internal fun lastLines(output: String, skip: (String) -> Boolean = { false }): List<String> {
  val last = ArrayList<String>()
  var end = output.length
  while (end > 0 && last.size < SHOWN_LINES) {
    val start = output.lastIndexOf('\n', end - 1) + 1
    val line = output.substring(start, minOf(end, start + LOOKED_AT + 1)).trimEnd()
    if (line.isNotBlank() && !skip(line)) last += shownLine(line)
    end = start - 1
  }
  return last.reversed()
}

/** The id of the commit that git says it made: `[branch 74145a5] subject`. Null when it says none. */
internal fun commitIdSaid(output: String): String? = Regex("(?m)^\\[[^\\]\\n]* ([0-9a-f]{7,64})\\]").find(output)?.groupValues?.get(1)

/**
 * Whether the commit [after], which the folder is at now, is the one this commit made. [before] is the commit the
 * folder was at, with its parents. A new commit stands on [before]. An amended commit stands where [before] stood.
 * A folder that is somewhere else was moved by someone else.
 */
internal fun commitIsOurs(before: String?, beforeParents: List<String>, after: String?, afterParents: List<String>, amend: Boolean): Boolean = when {
  after == null || after == before -> false
  amend -> before != null && afterParents == beforeParents
  else -> afterParents == listOfNotNull(before)
}

/** The most paths a sentence names. */
private const val NAMED_PATHS = 5

/** [reason] with a sentence about the files in [left]: j3 added them for the commit and could not take them out of the index again. */
internal fun withLeftStaged(reason: String, left: List<String>): String = when {
  left.isEmpty() -> reason
  left.size == 1 -> "$reason j3 added ${left.single()} for the commit and could not take it out of the index again. Run git rm --cached on it in a terminal."
  else -> "$reason j3 added ${left.size} files for the commit and could not take them out of the index again: ${left.take(NAMED_PATHS).joinToString(", ")}" +
          "${if (left.size > NAMED_PATHS) " and more" else ""}. Run git rm --cached on them in a terminal."
}

/** The files of a git folder that say a merge, a rebase, a cherry-pick or a revert is in progress there. */
private val BUSY_MARKS = listOf("MERGE_HEAD", "rebase-merge", "rebase-apply", "CHERRY_PICK_HEAD", "REVERT_HEAD")

/** Whether a merge, a rebase, a cherry-pick or a revert is in progress in [workDir]; null when git does not say. Reading only. */
internal fun operationInProgress(workDir: String, environment: Map<String, String> = emptyMap()): Boolean? {
  val gitDir = showGit(workDir, "rev-parse", "--absolute-git-dir", extraEnvironment = environment).takeIf { it.ok }?.output?.takeIf { j3.isWholePath(it) } ?: return null
  return BUSY_MARKS.any { Files.exists(Path.of(gitDir, it)) }
}

/** The git folder of [workDir] as an absolute path; null when git does not say. Reading only. */
internal fun gitDirOf(workDir: String, environment: Map<String, String> = emptyMap()): Path? =
  showGit(workDir, "rev-parse", "--absolute-git-dir", extraEnvironment = environment).takeIf { it.ok }?.output?.takeIf { j3.isWholePath(it) }?.let { Path.of(it) }

/**
 * Whether a merge, a rebase, a cherry-pick or a revert is in progress in the git folder [gitDir]. A mark that the
 * file system can neither find nor rule out is [Known.UNKNOWN], and so is a null [gitDir].
 */
internal fun operationState(gitDir: Path?): Known {
  if (gitDir == null) return Known.UNKNOWN
  var unknown = false
  for (mark in BUSY_MARKS) {
    val file = gitDir.resolve(mark)
    if (Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return Known.YES
    if (!Files.notExists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) unknown = true
  }
  return if (unknown) Known.UNKNOWN else Known.NO
}

/**
 * The commits that the merge open in [gitDir] merges, from its `MERGE_HEAD`: none when no merge is open, null when
 * the file is there and cannot be read.
 */
internal fun mergeHeadsOf(gitDir: Path?): List<String>? {
  val file = gitDir?.resolve("MERGE_HEAD") ?: return null
  return try {
    Files.readAllLines(file).map { it.trim().substringBefore(' ').substringBefore('\t') }.filter { it.isNotEmpty() }
  }
  catch (_: java.nio.file.NoSuchFileException) {
    emptyList()
  }
  catch (_: Exception) {
    null
  }
}

/** The paths as git reads a list of them from its input: each ended by a NUL. */
private fun pathList(paths: List<String>): ByteArray = paths.joinToString("") { "$it\u0000" }.toByteArray()

/** What says whether the last commit of a folder may be amended. [message] is the message of that commit. */
data class AmendFacts(val head: String?, val madeHere: Boolean, val onRemote: Boolean, val message: String?) {
  fun refusal(base: String?): String? = amendRefusal(head, base, madeHere, onRemote)
}

private val COMMIT_ID = Regex("[0-9a-fA-F]{7,64}")

/**
 * What git says about the last commit of [workDir], for a thread that started from the commit [base]. Reading
 * only. Null when git does not answer: nothing is amended then.
 */
internal fun readAmendFacts(workDir: String, base: String?, environment: Map<String, String> = emptyMap()): AmendFacts? {
  try {
    val head = showGit(workDir, "rev-parse", "--verify", "--quiet", "HEAD^{commit}", extraEnvironment = environment).takeIf { it.ok }?.output?.takeIf { COMMIT_ID.matches(it) }
               ?: return AmendFacts(null, madeHere = false, onRemote = false, message = null)
    // Only commit ids go onto the command line.
    val start = base?.takeIf { COMMIT_ID.matches(it) }
    val madeHere = start != null && start != head && showGit(workDir, "merge-base", "--is-ancestor", start, head, extraEnvironment = environment).ok
    val remotes = showGit(workDir, "for-each-ref", "--count=1", "--format=%(refname)", "--contains", head, "refs/remotes", extraEnvironment = environment)
    if (!remotes.ok) return null
    val message = showGit(workDir, "show", "--no-patch", "--no-ext-diff", "--no-textconv", "--format=%B", head, "--", extraEnvironment = environment).takeIf { it.ok }?.output
    return AmendFacts(head, madeHere, remotes.output.isNotEmpty(), message)
  }
  catch (_: GitUnavailable) {
    return null
  }
}

private const val COMMIT_TIMEOUT_SECONDS = 600L

/**
 * How long a git that writes gets to end by itself when it is stopped. A git that is killed leaves its lock file
 * on the index, and no git command works in the folder until someone removes it.
 */
internal const val GENTLE_STOP_MS = 3_000L

/**
 * Commits exactly the paths of [selection] in [workDir] with [message], with the user's own git: its settings,
 * identity, signing and hooks. j3 sets none of them and skips none. With [amend] the last commit is made again
 * with these paths added to it; with no path the message alone changes. [base] is the commit the thread started
 * from: only a commit after it that no remote has is amended.
 *
 * Everything is read first, and a folder that is no repository, on no branch, or in the middle of a merge or a
 * rebase is refused. Then the new files are added, and `git commit --only` takes the paths: what else is staged
 * stays staged and out of the commit. The paths go to git on its input, each as one literal path: a path is never
 * read as an option or as a pattern. The message is one argument.
 *
 * When no commit was made, the new files that were added for it are taken out of the index again. No file on disk
 * is touched. The commit does not take the folder's turn among the git commands ([oneGitAtATime]): a hook can wait
 * for [timeoutSeconds], and what j3 shows of the folder is read meanwhile. An interruption of the calling thread
 * stops the commit.
 */
/** What the index holds of [toAdd] after an add that also took [more], the files below a path that became a folder: the folder itself is no entry. */
internal fun stagedAfterAdd(toAdd: List<String>, more: List<String>): List<String> = toAdd.filter { path -> more.none { it.startsWith("$path/") } } + more

/** Why a new file of the list that is a folder now is not committed. */
private fun folderNow(path: String): String = "${lineOf(path, 120)} is a folder now, so j3 does not commit it."

internal fun commitFiles(
  workDir: String, selection: CommitSelection, message: String, amend: Boolean, base: String? = null,
  environment: Map<String, String> = emptyMap(), timeoutSeconds: Long = COMMIT_TIMEOUT_SECONDS,
  /** How long the end of what git and its hooks print is waited for after git ended. */
  outputWaitMs: Long = 10_000,
  /** With [amend]: the one commit that may be amended. A folder that is at another commit by now is left alone. */
  expectedHead: String? = null,
): CommitResult {
  selection.refusal?.let { return CommitResult.Refused(it) }
  if (message.isBlank()) return CommitResult.Refused("Write a commit message first.")
  val paths = selection.paths
  if (paths.isEmpty() && !amend) return CommitResult.Refused(NOTHING_TO_COMMIT)
  var added: List<String> = emptyList()
  // The added paths that the last commit already had before the commit: a deletion of them was staged.
  var hadBefore: Set<String> = emptySet()
  var branch: String? = null
  var before: String? = null
  var beforeParents: List<String> = emptyList()
  // Set when git commit was started: only from then on can a commit be this one's.
  var started = false

  /**
   * Runs [block] to its end although Stop is pressed again meanwhile: what puts the index back, and what says
   * whether a commit was made, is not cut short. Null when it was interrupted each time, or git is gone.
   */
  fun <T> steady(block: () -> T): T? {
    repeat(3) {
      try {
        return block()
      }
      catch (_: InterruptedException) {
        Thread.interrupted()
      }
      catch (_: GitUnavailable) {
        return null
      }
    }
    return null
  }
  fun headNow(): String? = showGit(workDir, "rev-parse", "--verify", "--quiet", "HEAD^{commit}", extraEnvironment = environment).takeIf { it.ok }?.output?.takeIf { COMMIT_ID.matches(it) }
  fun parentsOf(id: String): List<String>? =
    showGit(workDir, "rev-list", "--parents", "-n", "1", id, "--", extraEnvironment = environment).takeIf { it.ok }?.output?.split(' ')?.filter { it.isNotEmpty() }?.drop(1)

  /** The paths among [paths] that the last commit has. */
  fun inLastCommit(paths: List<String>): Set<String> =
    showGit(workDir, "--literal-pathspecs", "ls-tree", "-z", "--name-only", "HEAD", "--", *paths.toTypedArray(), extraEnvironment = environment).takeIf { it.ok }?.fields().orEmpty().toSet()

  /**
   * Takes the files that were added for the commit out of the index again, and gives the ones that are still in
   * it. The entry is removed, not reset: the index had none for these paths, whatever the last commit has. The
   * files themselves stay.
   */
  fun takeBack(): List<String> {
    if (added.isEmpty()) return emptyList()
    // A path that came into the last commit meanwhile is left in the index, whoever made that commit: taken out,
    // it would be staged as deleted. A path that the commit had before is taken out: its deletion was staged.
    val mine = added - (steady { inLastCommit(added) }.orEmpty() - hadBefore)
    if (mine.isEmpty()) {
      added = emptyList()
      return emptyList()
    }
    val removed = steady {
      runGit(
        workDir, "--literal-pathspecs", "rm", "--cached", "-f", "--quiet", "--pathspec-from-file=-", "--pathspec-file-nul", extraEnvironment = environment,
        stdin = pathList(mine), gentleStopMs = GENTLE_STOP_MS,
      )
    }
    if (removed?.ok == true) {
      added = emptyList()
      return emptyList()
    }
    // What the index still has of them. When even that cannot be read, all of them are named.
    val still = steady { showGit(workDir, "--literal-pathspecs", "ls-files", "-z", "--cached", "--", *mine.toTypedArray(), extraEnvironment = environment) }
    return still?.takeIf { it.ok }?.fields() ?: mine
  }
  fun refused(reason: String) = CommitResult.Refused(withLeftStaged(reason, takeBack()))

  /** The commit this call made, by where the folder stands now; null when it made none. */
  fun made(): String? {
    if (!started) return null
    val after = steady { headNow() } ?: return null
    val parents = steady { parentsOf(after) } ?: return null
    return after.takeIf { commitIsOurs(before, beforeParents, after, parents, amend) }
  }
  try {
    if (!WorktreeManager().isRepository(workDir)) return CommitResult.Refused("${j3.shownFullPath(workDir)} is not a git repository.")
    val on = showGit(workDir, "symbolic-ref", "--short", "-q", "HEAD", extraEnvironment = environment).takeIf { it.ok }?.output?.takeIf { it.isNotEmpty() }
             ?: return CommitResult.Refused("The folder is not on a branch, so j3 does not commit here.")
    branch = on
    when (operationInProgress(workDir, environment)) {
      null -> return CommitResult.Refused("j3 could not read the state of the folder, so it did not commit.")
      true -> return CommitResult.Refused("A merge or rebase is in progress in this folder. Finish it in a terminal first.")
      false -> {}
    }
    val facts = readAmendFacts(workDir, base, environment) ?: return CommitResult.Refused("j3 could not read the last commit, so it did not commit.")
    if (amend) facts.refusal(base)?.let { return CommitResult.Refused(it) }
    before = facts.head
    if (amend && expectedHead != null && before != expectedHead) return CommitResult.Refused(HEAD_MOVED)
    beforeParents = facts.head?.let { parentsOf(it) ?: return CommitResult.Refused("j3 could not read the last commit, so it did not commit.") } ?: emptyList()
    // A tracked path of the list that is a folder now: `commit --only` would take what is staged in it, which no list
    // showed. Only a moved submodule pointer is a folder by right: the index has it as one entry of mode 160000.
    val trackedFolders = selection.tracked.filter { java.nio.file.Files.isDirectory(java.nio.file.Path.of(workDir, it), java.nio.file.LinkOption.NOFOLLOW_LINKS) }
    if (trackedFolders.isNotEmpty()) {
      val entries = showGit(workDir, "--literal-pathspecs", "ls-files", "-z", "-s", "--", *trackedFolders.toTypedArray(), extraEnvironment = environment)
      if (!entries.ok) return CommitResult.Refused("j3 could not read the index, so it did not commit.")
      // Each entry is `<mode> <id> <stage>\t<path>`.
      val pointers = entries.fields().filter { it.startsWith("160000 ") }.mapTo(HashSet()) { it.substringAfter('\t') }
      trackedFolders.firstOrNull { it !in pointers }?.let { return CommitResult.Refused(folderNow(it)) }
    }
    // A new file is added only when the index does not have it yet: what someone else staged is not j3's to take back.
    if (selection.untracked.isNotEmpty()) {
      // After `--` every word is a path, and a literal one.
      val staged = showGit(workDir, "--literal-pathspecs", "ls-files", "-z", "--cached", "--", *selection.untracked.toTypedArray(), extraEnvironment = environment)
      if (!staged.ok) return CommitResult.Refused("j3 could not read the index, so it did not commit.")
      val toAdd = selection.untracked - staged.fields().toSet()
      // A new file of the list that is a folder now: git would add all it holds, which no list showed.
      toAdd.firstOrNull { java.nio.file.Files.isDirectory(java.nio.file.Path.of(workDir, it), java.nio.file.LinkOption.NOFOLLOW_LINKS) }
        ?.let { return CommitResult.Refused(folderNow(it)) }
      if (toAdd.isNotEmpty()) {
        hadBefore = inLastCommit(toAdd)
        added = toAdd
        val add = runGit(
          workDir, "--literal-pathspecs", "add", "--pathspec-from-file=-", "--pathspec-file-nul", extraEnvironment = environment + ENGLISH, stdin = pathList(toAdd),
          gentleStopMs = GENTLE_STOP_MS,
        )
        if (!add.ok) return refused(commitResult(1, add.output + "\n" + add.errors, timedOut = false, stopped = false)!!)
        // What the index has now for those paths: one that became a folder after the look took what is in it.
        val now = showGit(workDir, "--literal-pathspecs", "ls-files", "-z", "--cached", "--", *toAdd.toTypedArray(), extraEnvironment = environment)
        if (!now.ok) return refused("j3 could not read the index, so it did not commit.")
        val wanted = toAdd.toSet()
        val more = now.fields().filter { it !in wanted }
        if (more.isNotEmpty()) {
          // The index has the files below the folder, and no entry for the folder itself: those are taken back.
          added = stagedAfterAdd(toAdd, more)
          return refused(folderNow(toAdd.firstOrNull { path -> more.any { it.startsWith("$path/") } } ?: toAdd.first()))
        }
      }
    }
    val command = listOf("git", "--literal-pathspecs", "commit", "--only") + (if (amend) listOf("--amend") else emptyList()) + "--message=$message" +
                  (if (paths.isEmpty()) emptyList() else listOf("--pathspec-from-file=-", "--pathspec-file-nul"))
    var stopped = false
    started = true
    val run = try {
      runProcess(
        workDir, command, timeoutSeconds, mapOf("GIT_TERMINAL_PROMPT" to "0") + ENGLISH + environment, stdin = if (paths.isEmpty()) null else pathList(paths),
        readerWaitMs = outputWaitMs, gentleStopMs = GENTLE_STOP_MS,
      )
    }
    catch (_: InterruptedException) {
      // Stop was pressed: the commit and what it started are ended by now. The flag is taken off for the commands below.
      Thread.interrupted()
      stopped = true
      null
    }
    val timedOut = run != null && !run.ok && run.errors.endsWith("did not finish within $timeoutSeconds seconds.")
    // git ended and its answer could not be read to its end: a hook held the output open, or printed without end.
    val unread = run != null && !run.ok && (run.errors.endsWith(LEFT_BEHIND) || " printed more than " in run.errors)
    val id = when {
      // git says it made the commit. The id is this commit's when the folder stands where it would stand; when
      // the folder has moved on since, it is the id that git printed.
      run?.ok == true -> made() ?: commitIdSaid(run.output) ?: steady { headNow() }
      // Nobody heard how git ended: the commit is what the folder says. A folder that someone else moved is not this commit.
      stopped || timedOut || unread -> made()
      // git said no. Wherever the folder is now, this commit was not made.
      else -> null
    }
    if (id != null) return CommitResult.Done(id.take(7), on, paths.size, amended = amend)
    return refused(commitResult(1, run?.let { it.output + "\n" + it.errors }.orEmpty(), timedOut, stopped) ?: "The commit did not finish.")
  }
  catch (_: GitUnavailable) {
    return refused("git was not found.")
  }
  catch (_: InterruptedException) {
    // Stop was pressed while j3 read the folder, added the new files, or waited for its turn.
    Thread.interrupted()
    val id = made()
    val on = branch
    return if (id != null && on != null) CommitResult.Done(id.take(7), on, paths.size, amended = amend) else refused(commitResult(1, "", timedOut = false, stopped = true)!!)
  }
}

/** git's own words are read to tell why a commit was refused: they are asked for in English. */
internal val ENGLISH = mapOf("LANGUAGE" to "en")

/** Where the commit of one thread is. */
sealed interface CommitState {
  data object Idle : CommitState
  data object Running : CommitState
  data class Done(val text: String) : CommitState
  data class Failed(val reason: String) : CommitState
}

/** What the Changes window says of a commit that was made. */
fun commitDoneText(done: CommitResult.Done): String =
  if (done.amended) "Amended ${done.id}." else "Committed ${if (done.files == 1) "1 file" else "${done.files} files"} to ${done.branch} as ${done.id}."

/**
 * The commits of the threads. One commit per thread runs at a time. [commit] runs git: [start] is not for the UI
 * thread, and it returns when the commit is over.
 */
class Commits(
  /** For an amend of one given commit: [expectedHead] goes with its own request, and with no other. Without it, such an amend runs as any other. */
  private val commitExpecting: ((workDir: String, selection: CommitSelection, message: String, amend: Boolean, base: String?, expectedHead: String) -> CommitResult)? = null,
  private val commit: (workDir: String, selection: CommitSelection, message: String, amend: Boolean, base: String?) -> CommitResult,
) {
  private val runners = HashMap<String, Thread>()
  private val _states = MutableStateFlow<Map<String, CommitState>>(emptyMap())

  /** The state of each thread that has one. */
  val states: StateFlow<Map<String, CommitState>> = _states

  fun stateOf(threadId: String): CommitState = _states.value[threadId] ?: CommitState.Idle

  private fun set(threadId: String, state: CommitState) {
    _states.value = if (state == CommitState.Idle) _states.value - threadId else _states.value + (threadId to state)
  }

  /** Commits for the thread and says how it ended. Null, and nothing runs, while a commit of the thread runs. */
  fun start(threadId: String, workDir: String, selection: CommitSelection, message: String, amend: Boolean, base: String?, expectedHead: String? = null): CommitResult? {
    synchronized(this) {
      if (stateOf(threadId) is CommitState.Running) return null
      runners[threadId] = Thread.currentThread()
      set(threadId, CommitState.Running)
    }
    val result = try {
      if (expectedHead != null && commitExpecting != null) commitExpecting(workDir, selection, message, amend, base, expectedHead) else commit(workDir, selection, message, amend, base)
    }
    catch (e: Exception) {
      // What went wrong inside is not shown: it can hold an address with a secret in it.
      CommitResult.Refused("The commit did not finish.")
    }
    synchronized(this) {
      runners.remove(threadId)
      // A Stop that came after the commit ended is not left for whatever this thread does next.
      Thread.interrupted()
      set(threadId, when (result) {
        is CommitResult.Done -> CommitState.Done(commitDoneText(result))
        is CommitResult.Refused -> CommitState.Failed(result.reason)
      })
    }
    return result
  }

  /** Stops the commit of the thread that runs: git and what it started are killed, and the index is put back. */
  fun stop(threadId: String) = synchronized(this) { runners[threadId]?.interrupt() }

  /** Clears a result. A commit that runs goes on. */
  fun dismiss(threadId: String) = synchronized(this) {
    if (stateOf(threadId) !is CommitState.Running) set(threadId, CommitState.Idle)
  }

  /** Forgets every thread that [keep] does not accept and that has no commit running. */
  fun retain(keep: (String) -> Boolean) = synchronized(this) {
    for (threadId in ArrayList(_states.value.keys)) if (!keep(threadId) && stateOf(threadId) !is CommitState.Running) set(threadId, CommitState.Idle)
  }
}
