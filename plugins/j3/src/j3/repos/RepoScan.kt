package j3.repos

/** An entry of a folder: its [name], whether it is a [folder], and whether it is a [link] to another place. */
data class Entry(val name: String, val folder: Boolean, val link: Boolean)

private val SKIPPED = setOf("node_modules", "vendor", "build", "out", "dist", "target", "Pods", "DerivedData", "__pycache__")

/** Whether the scan passes over a folder of this [name]: hidden folders, folders of dependencies and build output. */
fun skippedByName(name: String): Boolean = name.startsWith(".") || name in SKIPPED || name.startsWith("bazel-")

/**
 * The names of the folders among [entries] that the scan looks at next, in the order of their names: no link, no
 * folder that is [skippedByName], and no more than [room] of them. More are never asked about, so they are not kept.
 */
internal fun scanQueueFor(entries: List<Entry>, room: Int): List<String> {
  if (room <= 0) return emptyList()
  val names = ArrayList<String>()
  for (entry in entries) if (entry.folder && !entry.link && !skippedByName(entry.name)) names += entry.name
  names.sort()
  return if (names.size > room) names.subList(0, room) else names
}

/**
 * The repositories in the folder [project] and up to [maxDepth] levels below it. [list] gives the entries of a
 * folder, null when it cannot be read. The project folder is [RepoKind.SELF] when it has `.git`. Below it, level
 * by level, a folder with `.git`, a file or a folder, is a [RepoKind.SIBLING], and nothing inside it is looked at.
 * Links are never followed, and [skippedByName] folders are passed over. git is not asked what it ignores: a
 * repository inside a folder that another one ignores is a sibling too. At most [maxFolders] folders are listed. A folder
 * that [passOver] names is not looked at ([j3.projects.passedOver]).
 */
fun scanFolder(project: String, list: (String) -> List<Entry>?, maxDepth: Int = 2, maxFolders: Int = 2000, passOver: (String) -> Boolean = { false }): ScanResult {
  val top = project.trimEnd('/').ifEmpty { "/" }
  val repos = ArrayList<Repo>()
  var looked = 0
  var level = listOf(top)
  var depth = 0
  var capped = false
  while (level.isNotEmpty() && depth <= maxDepth) {
    val next = ArrayList<String>()
    for ((at, folder) in level.withIndex()) {
      if (looked >= maxFolders) {
        capped = true
        next.clear()
        break
      }
      looked++
      // A folder that the scan passes over is not looked at, and does not cap it.
      val entries = (list(folder) ?: continue).filter { !it.folder || it.link || !passOver("${folder.trimEnd('/')}/${it.name}") }
      val isRepo = entries.any { it.name == ".git" && !it.link }
      if (isRepo) repos += if (depth == 0) Repo(top, top, folderName(top), RepoKind.SELF) else Repo(folder, top, folder.removePrefix(top).trim('/'), RepoKind.SIBLING)
      // The files of a repository below the project are its own. The project folder is looked into also when it is one.
      if (isRepo && depth > 0) continue
      if (depth < maxDepth) {
        // What the scan may still look at after this folder and the folders that wait already.
        val room = maxFolders - looked - (level.size - at - 1) - next.size
        val wanted = entries.count { it.folder && !it.link && !skippedByName(it.name) }
        val taken = scanQueueFor(entries, room)
        if (taken.size < wanted) capped = true
        for (name in taken) next += "${folder.trimEnd('/')}/$name"
      }
    }
    level = next
    depth++
  }
  return ScanResult(repos, looked, capped)
}

/**
 * The paths of the submodules that a `.gitmodules` file names, each once, in the order of the file. A path that is
 * absolute, empty, has `..` or `.git` as a part, or has a NUL, a line break or an escape in it is left out: it
 * names no folder inside the repository that j3 may read.
 */
fun submodulePaths(gitmodules: String): List<String> {
  val paths = LinkedHashSet<String>()
  var inSubmodule = false
  for (raw in gitmodules.lines()) {
    val line = raw.trim()
    if (line.startsWith("[")) {
      inSubmodule = line.startsWith("[submodule ")
      continue
    }
    if (!inSubmodule || line.startsWith("#") || line.startsWith(";")) continue
    val key = line.substringBefore('=', "").trim()
    if (!key.equals("path", ignoreCase = true) || '=' !in line) continue
    var value = line.substringAfter('=').trim()
    if (value.length >= 2 && value.startsWith('"') && value.endsWith('"')) value = value.substring(1, value.length - 1)
    value = value.trimEnd('/')
    val parts = value.split('/')
    val refused = value.isEmpty() || value.startsWith("/") || '\\' in value || '"' in value || value.any { it == '\u0000' || it == '\n' || it == '\r' } ||
                  parts.any { it == ".." || it == "." || it.isEmpty() || it.equals(".git", ignoreCase = true) }
    if (!refused) paths += value
  }
  return paths.toList()
}

/** How a submodule stands, by the first character of its line in `git submodule status`. */
enum class SubmoduleStatus { OK, NOT_INITIALISED, MOVED, CONFLICT }

/** The state of one submodule. [id] is the commit that its line names. */
data class SubmoduleState(val status: SubmoduleStatus, val id: String)

private val STATUS_LINE = Regex("([ +\\-U])([0-9a-f]{7,64}) (.+)")

/** The state of each submodule by its path, from what `git submodule status` printed. A line of another form is passed over. */
fun submoduleStates(statusOutput: String): Map<String, SubmoduleState> {
  val states = LinkedHashMap<String, SubmoduleState>()
  for (line in statusOutput.lines()) {
    val match = STATUS_LINE.matchEntire(line) ?: continue
    val status = when (match.groupValues[1]) {
      " " -> SubmoduleStatus.OK
      "-" -> SubmoduleStatus.NOT_INITIALISED
      "+" -> SubmoduleStatus.MOVED
      else -> SubmoduleStatus.CONFLICT
    }
    // After the path git says what the commit is called, in brackets. A submodule that is not initialised has none.
    val path = match.groupValues[3].let { rest -> if (status == SubmoduleStatus.NOT_INITIALISED) rest else rest.replace(Regex(" \\([^()]*\\)$"), "") }
    states[path] = SubmoduleState(status, match.groupValues[2])
  }
  return states
}

private val INDEX_ENTRY = Regex("160000 ([0-9a-f]{7,64}) ([0-3])\t(.+)", RegexOption.DOT_MATCHES_ALL)

/**
 * What `git submodule status` would say, from the [entries] of `git ls-files --stage` for the paths of the
 * submodules: that command starts no other program, and `git submodule` does. [initialised] says whether the folder
 * of a path has a repository in it: a path without one is not initialised, also when it is in conflict. A path
 * that is in conflict is said once. A submodule whose commit is not the recorded one is not told apart here. Each
 * line of a path with a repository ends in ` (index)`, where git says what the commit is called: [submoduleStates]
 * takes one such end off, and a path that ends in brackets itself comes through whole.
 */
fun statusFromIndex(entries: List<String>, initialised: (path: String) -> Boolean): String {
  val lines = LinkedHashMap<String, String>()
  for (entry in entries) {
    val match = INDEX_ENTRY.matchEntire(entry) ?: continue
    val (id, stage, path) = match.destructured
    if (path in lines || '\n' in path) continue
    lines[path] = if (!initialised(path)) "-$id $path" else (if (stage != "0") "U" else " ") + "$id $path (index)"
  }
  return lines.values.joinToString("") { it + "\n" }
}

/** How deep submodules of submodules are read, and how many repositories a project has at most. */
const val SUBMODULE_DEPTH = 5
const val REPOS_MAX = 200

/**
 * [repos] with the submodules of each, right after it. [read] gives, for the root of a repository, the text of its
 * `.gitmodules` file and what one `git submodule status` printed there; each is null when it could not be read. It
 * is asked once for each initialised repository, and again for each initialised submodule that is found, to
 * [SUBMODULE_DEPTH] levels and [REPOS_MAX] repositories in all. [inside] says whether the folder of a submodule,
 * the path [path] in the repository [root], lies in that repository and is reached through no link: a submodule
 * that is not is left out, and is not read. A submodule whose state git did not say counts as not initialised.
 */
fun withSubmodules(
  repos: List<Repo>, inside: (root: String, path: String) -> Boolean = { _, _ -> true }, read: (root: String) -> Pair<String?, String?>,
): List<Repo> {
  val result = ArrayList<Repo>()
  val roots = HashSet<String>()
  // A submodule that the scan also found as a folder with `.git` is listed as the submodule.
  val asSubmodule = HashSet<String>()
  fun add(repo: Repo, depth: Int) {
    if (result.size >= REPOS_MAX || !roots.add(repo.root)) return
    result += repo
    if (!repo.initialised || depth >= SUBMODULE_DEPTH) return
    val (gitmodules, status) = read(repo.root)
    val paths = gitmodules?.let { submodulePaths(it) }.orEmpty()
    if (paths.isEmpty()) return
    val states = status?.let { submoduleStates(it) }.orEmpty()
    for (path in paths) {
      if (!inside(repo.root, path)) continue
      val root = "${repo.root.trimEnd('/')}/$path"
      val state = states[path]?.status
      asSubmodule += root
      add(Repo(root, repo.project, root.removePrefix(repo.project).trim('/'), RepoKind.SUBMODULE, parent = repo.root, initialised = state != null && state != SubmoduleStatus.NOT_INITIALISED), depth + 1)
    }
  }
  // The repositories that hold others come first, so that a submodule is met under its repository.
  for (repo in repos.sortedBy { it.root.length }) if (repo.root !in asSubmodule) add(repo, 0)
  // In the order that was given, each repository followed by its submodules.
  val order = repos.filter { it.root !in asSubmodule }.map { it.root }
  fun top(repo: Repo): String {
    var at = repo
    while (true) at = result.firstOrNull { it.root == at.parent } ?: return at.root
  }
  return result.withIndex().sortedWith(compareBy({ order.indexOf(top(it.value)) }, { it.index })).map { it.value }
}
