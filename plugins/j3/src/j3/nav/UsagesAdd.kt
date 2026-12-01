package j3.nav

import j3.sessions.ThreadQuote
import j3.threads.J3Thread

/** Where `Add to message` of a list of usages goes: [Into] the box of a thread, or nowhere, with what its button says then ([Off]). */
sealed interface UsagesAdd {
  data class Into(val threadId: String) : UsagesAdd
  data class Off(val tip: String) : UsagesAdd
}

/** What a project is called in the lines about usages: the name of its folder. */
fun usagesProjectName(project: String): String = project.trimEnd('/').substringAfterLast('/').ifEmpty { project }

/**
 * Where a list of usages found in the project [project] may be added: only the box of the thread in front
 * ([front]), and only when that thread is of that project and not settled. Any other thread in front, or none,
 * and the button is off and says which project's thread it needs. A list never goes to a thread of another project.
 */
fun usagesAdd(project: String, front: J3Thread?, isScratch: (String) -> Boolean = { j3.threads.Scratch.isScratch(it) }): UsagesAdd =
  if (front != null && front.state != j3.threads.ThreadState.SETTLED && j3.sessions.ofSameProject(project, front.projectPath, isScratch)) UsagesAdd.Into(front.id)
  else UsagesAdd.Off("Open a thread of ${usagesProjectName(project)} to add this")

/** What heads the quoted block of a list of usages: `Usages of Save · shop`, [title] being `Usages of Save`. */
fun usagesQuoteHead(title: String, project: String): String = j3.sessions.quoteHead("$title · ${usagesProjectName(project)}", 0, plain = true)

/**
 * A list of usages ([text], headed [title]) of the project [project] as a quoted block for the box of the thread
 * [threadId]: of that project ([ThreadQuote.fromProject]), so that it goes with a message only while its thread is
 * of that project, as any block does; of no other thread and of no turn.
 */
fun usagesQuote(id: String, threadId: String, title: String, project: String, text: String): ThreadQuote =
  ThreadQuote(id, threadId, usagesQuoteHead(title, project), 0, text.take(j3.sessions.QUOTE_MAX_CHARS + 2), fromProject = project, plain = true)

/** How a press of `Add to message` ended: the block is in the box of a thread, the button is off and says why, or that box is full. */
sealed interface UsagesPut {
  data class Added(val threadId: String) : UsagesPut
  data class Off(val tip: String) : UsagesPut
  data object Full : UsagesPut
}

/**
 * `Add to message` of a list of usages ([text], headed [title]) found in the project [project]: the block [id] is
 * put into the box of the thread in front ([front], asked on the UI thread; it reads what is kept in memory) when
 * that thread is of the project ([usagesAdd]). The thread in front is asked again in the one step that puts the
 * block in ([j3.sessions.ThreadQuotes.addWhen]): when by then another thread is in front, or that thread is of
 * another project or settled, nothing is put in, and what the button says when it is off is given. Nothing is sent.
 */
fun putUsages(
  quotes: j3.sessions.ThreadQuotes, project: String, front: () -> J3Thread?, title: String, text: String, id: String,
  isScratch: (String) -> Boolean = { j3.threads.Scratch.isScratch(it) },
): UsagesPut {
  val to = usagesAdd(project, front(), isScratch)
  if (to !is UsagesAdd.Into) return UsagesPut.Off((to as UsagesAdd.Off).tip)
  var now: UsagesAdd = to
  val put = quotes.addWhen(to.threadId, usagesQuote(id, to.threadId, title, project, text)) {
    now = usagesAdd(project, front(), isScratch)
    now == to
  }
  return when (put) {
    true -> UsagesPut.Added(to.threadId)
    false -> UsagesPut.Off((now as? UsagesAdd.Off)?.tip ?: (usagesAdd(project, null, isScratch) as UsagesAdd.Off).tip)
    null -> UsagesPut.Full
  }
}
