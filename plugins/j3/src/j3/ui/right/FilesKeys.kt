package j3.ui.right

/** What a key of the tree does. */
sealed interface KeyAct {
  data class Run(val target: FileTarget, val act: FileAct) : KeyAct
  data class Say(val text: String) : KeyAct
  data object Pass : KeyAct
}

const val WHY_SELECT_PROJECT = "Select a project to make a file in it."
const val WHY_IGNORED_NEW = "Git ignores this folder: nothing new goes into it."

/**
 * What the key of [act] does in the tree, with the row [picked] (null for none) and [top], the row of the one folder
 * shown (null for several). A key whose entry is dim says why. Cmd+N is the tree's own: with nothing picked it makes
 * a file at the top, and where nothing new can go it says why. It never falls through to a new thread. Another key
 * with no entry for the row is left to the tree and the window.
 */
fun keyAct(act: FileAct, picked: FileTarget?, top: FileTarget?, facts: (FileTarget) -> MenuFacts): KeyAct {
  val target = picked ?: top.takeIf { act == FileAct.NEW_FILE } ?: return if (act == FileAct.NEW_FILE) KeyAct.Say(WHY_SELECT_PROJECT) else KeyAct.Pass
  val entry = filesMenu(target, facts(target)).flatMap { listOf(it) + it.sub }.firstOrNull { it.act == act }
  return when {
    entry == null -> if (act == FileAct.NEW_FILE) KeyAct.Say(WHY_IGNORED_NEW) else KeyAct.Pass
    entry.why != null -> KeyAct.Say(entry.why)
    else -> KeyAct.Run(target, act)
  }
}
