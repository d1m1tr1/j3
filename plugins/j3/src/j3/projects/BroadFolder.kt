package j3.projects

import j3.noEndSlash
import j3.shownFullPath
import j3.userHome
import java.nio.file.Path

/** A folder too large to be a good project: the whole disk, the home folder, a folder above it, or a volume. */
enum class Broad { ROOT, HOME, ABOVE_HOME, VOLUME }

/**
 * The guarded folders of the home folder, by their paths in it: macOS asks the user before an app reads them.
 * iCloud Drive is `Library/Mobile Documents`.
 */
val GUARDED_HOME_FOLDERS: List<String> = listOf("Desktop", "Documents", "Downloads", "Music", "Movies", "Pictures", "Public", "Library/Mobile Documents")

/** The folder of the volumes of a Mac. */
const val VOLUMES = "/Volumes"

/** [path] made absolute and normal, without a slash at its end. Nothing is read from the disk, and no link is resolved. */
internal fun normalPath(path: String, windows: Boolean = j3.agents.ON_WINDOWS): String = try {
  noEndSlash(J3Projects.normalise(path, windows), windows)
}
catch (_: Exception) {
  path
}

/** Whether [path] is [folder] or lies in it. Both are normal paths. */
internal fun isIn(path: String, folder: String): Boolean = path == folder || j3.liesInFolder(path, folder)

/**
 * The kind of [path] when it is too large to be a good project: `/`, the [home] folder, a folder that holds the home
 * folder, or a volume (`/Volumes` or a folder right in it; on [windows] a drive). Null for any other folder. Paths
 * are compared as they are written, made absolute and normal: nothing is read, and a link is not followed.
 */
fun broadFolder(path: String, home: String = j3.userHome(), windows: Boolean = j3.agents.ON_WINDOWS): Broad? {
  val folder = normalPath(path, windows)
  val own = normalPath(home, windows)
  return when {
    folder == "/" -> Broad.ROOT
    // Windows has a root for each drive: the one of the home folder is that of the system.
    windows && folder.endsWith("/") -> if (isIn(own, folder)) Broad.ROOT else Broad.VOLUME
    folder == own -> Broad.HOME
    isIn(own, folder) -> Broad.ABOVE_HOME
    folder == VOLUMES || (Path.of(folder).parent?.toString() == VOLUMES) -> Broad.VOLUME
    else -> null
  }
}

/**
 * Whether a walk that started at [top] passes over the folder [path]: `~/Library`, a guarded home folder
 * ([GUARDED_HOME_FOLDERS]) or [VOLUMES], when the walk entered it from outside. A walk that started in such a folder
 * looks into it. Nothing is read from the disk.
 */
fun passedOver(path: String, top: String, home: String = j3.userHome()): Boolean {
  val folder = normalPath(path)
  val start = normalPath(top)
  if (folder == start) return false
  val own = normalPath(home)
  val guarded = listOf("$own/Library", VOLUMES) + GUARDED_HOME_FOLDERS.map { "$own/$it" }
  return guarded.any { isIn(folder, it) && !isIn(start, it) }
}

/**
 * The flag of `git status` for untracked files in the repository at [root]: `--untracked-files=no` when [root] is a
 * [broadFolder], so that git does not go through the whole home folder; else [otherwise].
 */
fun untrackedFlag(root: String, otherwise: String, home: String = j3.userHome()): String =
  if (broadFolder(root, home) != null) "--untracked-files=no" else otherwise

/** The words of the question about a [broadFolder]: its title, what the folder is, the limits, and the line beside the buttons. */
data class BroadQuestion(val title: String, val text: String, val limitsHead: String, val limits: List<String>, val footer: String)

/** What j3 does with a [broadFolder] project, as the question lists it. */
val BROAD_LIMITS: List<String> = listOf("j3 lists none of its files for @ and search", "j3 looks for repositories only in the folder itself", "Git lists no untracked files of it")

/** The buttons of the question. */
const val CHOOSE_INSIDE = "Choose a Folder Inside…"
const val ADD_ANYWAY = "Add Anyway"
const val KEEP_IT = "Keep It"

/**
 * The question about [path], a folder of the kind [broad], with the home folder as `~`: when it is added, or once for
 * a project that j3 has already ([existing]).
 */
fun broadQuestion(path: String, broad: Broad, home: String = j3.userHome(), existing: Boolean = false, mac: Boolean = com.intellij.util.system.OS.CURRENT == com.intellij.util.system.OS.macOS): BroadQuestion {
  val folder = normalPath(path)
  val shown = if (folder == normalPath(home)) "~" else shownFullPath(folder)
  val what = when (broad) {
    Broad.ROOT -> "It is the whole disk: the system, the folders of every user and the other disks."
    Broad.HOME -> "It is your whole home folder: settings, documents, photos and libraries."
    Broad.ABOVE_HOME -> "It holds your home folder and the folders of other users."
    Broad.VOLUME -> "It is a whole disk."
  }
  if (existing) {
    val short = when (broad) {
      Broad.ROOT -> "It is the whole disk."
      Broad.HOME -> "It is your whole home folder."
      Broad.ABOVE_HOME -> "It holds your home folder."
      Broad.VOLUME -> "It is a whole disk."
    }
    return BroadQuestion("$shown is a project of j3", "$short j3 now looks into less of it:", "", BROAD_LIMITS, "A folder inside it is a better project. j3 says this once.")
  }
  return BroadQuestion(
    "$shown is not a good project", "$what ${if (mac) BROAD_TAIL_MAC else BROAD_TAIL}", "If you add it anyway:", BROAD_LIMITS, "A folder inside it is a better project.",
  )
}

private const val BROAD_TAIL = "An agent that works here can read all of it."
private const val BROAD_TAIL_MAC = "An agent that works here can read all of it, and macOS can ask you to let j3 into Documents, Desktop and other folders."
