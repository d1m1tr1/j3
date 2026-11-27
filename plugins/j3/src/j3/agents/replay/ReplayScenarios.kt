package j3.agents.replay

import com.agentclientprotocol.annotations.UnstableApi
import com.agentclientprotocol.model.ContentBlock
import com.agentclientprotocol.model.ElicitationPropertySchema
import com.agentclientprotocol.model.ElicitationSchema
import com.agentclientprotocol.model.EnumOption
import com.agentclientprotocol.model.MultiSelectItems
import com.agentclientprotocol.model.TitledMultiSelectItems
import com.agentclientprotocol.model.PlanEntry
import com.agentclientprotocol.model.PlanEntryPriority
import com.agentclientprotocol.model.PlanEntryStatus
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.ToolCallContent
import com.agentclientprotocol.model.ToolCallId
import com.agentclientprotocol.model.ToolCallLocation
import com.agentclientprotocol.model.ToolCallStatus
import com.agentclientprotocol.model.ToolKind

/** One thing the Replay agent does during a turn. */
internal sealed interface ReplayStep {
  data class Send(val update: SessionUpdate) : ReplayStep

  /**
   * Asks the user; continues with [allowed] or [refused]. [kind] and [locations] are what the request itself claims,
   * which a misbehaving agent can make different from what it announced for the tool call.
   */
  data class Ask(
    val toolCallId: String, val title: String, val allowed: List<ReplayStep>, val refused: List<ReplayStep>,
    val kind: ToolKind? = null, val locations: List<String> = emptyList(),
  ) : ReplayStep

  /**
   * The end of planning: announces a `switch_mode` tool call that carries [plan], and asks the user what to do next.
   * Then it changes its mode to the one the answer stands for and says so. Only in the mode `plan`.
   */
  data class PlanReview(
    val toolCallId: String, val plan: String,
    /** As Codex does it: no tool call is announced, and the plan is in the request's raw input. */
    val unannounced: Boolean = false,
  ) : ReplayStep

  /** Asks the user a question and waits. Then says what it was told, or plays [unanswered]. */
  @OptIn(UnstableApi::class)
  data class Question(val message: String, val schema: ElicitationSchema, val unanswered: List<ReplayStep>) : ReplayStep
}

/** Recorded turns. A scenario is picked by the text of the prompt; anything unknown plays [showcase]. */
internal object ReplayScenarios {
  fun byPrompt(prompt: String): List<ReplayStep> = when (prompt.trim().lowercase()) {
    "long" -> long
    "edit-outside" -> editOutside
    "two-asks" -> twoAsks
    "bait-kind" -> baitKind
    "bait-path" -> baitPath
    "plan" -> plan
    "plan-unannounced" -> listOf(ReplayStep.PlanReview("plan-review:1", "1. Add the column\n2. Test it", unannounced = true))
    "ask-unannounced" -> askUnannounced
    "question" -> question
    "two-questions" -> twoQuestions
    "markdown" -> message(MARKDOWN, 6)
    "markdown-cut" -> message(MARKDOWN.substringBefore("  links.find"), 3)
    else -> showcase
  }

  /** An answer with every kind of markdown the chat draws. */
  private val MARKDOWN = """
    ## What changed

    Links now carry an `expiresAt` and the resolver **refuses** them after that time. ~~Old links keep working.~~

    - New column in migration `0042`
    - A check in `ShareLink.resolve`, see https://example.com/docs

    ```kotlin
    fun resolve(token: String, now: Instant): Draft? =
      links.find(token)?.takeIf { it.expiresAt > now }?.draft()
    ```

    | Case | Result |
    |---|---|
    | Link younger than 7 days | opens the draft |
    | Older | 404 |
  """.trimIndent()

  private fun message(text: String, chunks: Int): List<ReplayStep> {
    val size = (text.length + chunks - 1) / chunks
    return text.chunked(size).map { ReplayStep.Send(SessionUpdate.AgentMessageChunk(ContentBlock.Text(it))) }
  }

  private fun planEntry(text: String, done: Boolean) =
    PlanEntry(text, PlanEntryPriority.MEDIUM, if (done) PlanEntryStatus.COMPLETED else PlanEntryStatus.PENDING)

  /** Every kind of thing the chat has to render: a thought, a plan, tool calls, a file edit, an approval and markdown. */
  val showcase: List<ReplayStep> = listOf(
    ReplayStep.Send(SessionUpdate.AgentThoughtChunk(ContentBlock.Text("Looking at the project."))),
    ReplayStep.Send(SessionUpdate.PlanUpdate(listOf(planEntry("Read hello.txt", false), planEntry("Say hello", false)))),
    ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("read-1"), "Read src/hello.txt", ToolKind.READ, ToolCallStatus.PENDING)),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(
      ToolCallId("read-1"), status = ToolCallStatus.COMPLETED,
      content = listOf(ToolCallContent.Content(ContentBlock.Text("hi"))),
    )),
    ReplayStep.Send(SessionUpdate.ToolCall(
      ToolCallId("edit-1"), "Edit src/hello.txt", ToolKind.EDIT, ToolCallStatus.PENDING, locations = listOf(ToolCallLocation("src/hello.txt")),
    )),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(
      ToolCallId("edit-1"), status = ToolCallStatus.COMPLETED,
      content = listOf(ToolCallContent.Diff("src/hello.txt", newText = "hello", oldText = "hi")),
    )),
    ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("run-1"), "Run echo hello", ToolKind.EXECUTE, ToolCallStatus.PENDING)),
    ReplayStep.Ask(
      toolCallId = "run-1",
      title = "Run `echo hello`?",
      allowed = listOf(
        ReplayStep.Send(SessionUpdate.ToolCallUpdate(
          ToolCallId("run-1"), status = ToolCallStatus.COMPLETED,
          content = listOf(ToolCallContent.Content(ContentBlock.Text("hello"))),
        )),
      ) + message("Done. **hello.txt** now says hello.", 6),
      refused = listOf(
        ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId("run-1"), status = ToolCallStatus.FAILED)),
      ) + message("Skipped the command.", 2),
    ),
  )

  private fun done(id: String) = ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId(id), status = ToolCallStatus.COMPLETED))

  private fun failed(id: String) = ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId(id), status = ToolCallStatus.FAILED))

  /** Wants to change a file that is not in the project. */
  val editOutside: List<ReplayStep> = listOf(
    ReplayStep.Send(SessionUpdate.ToolCall(
      ToolCallId("edit-out"), "Edit /outside/j3-outside.txt", ToolKind.EDIT, ToolCallStatus.PENDING,
      locations = listOf(ToolCallLocation("/outside/j3-outside.txt")),
    )),
    ReplayStep.Ask("edit-out", "Edit `/outside/j3-outside.txt`?", allowed = listOf(done("edit-out")) + message("Edited.", 1),
                   refused = listOf(failed("edit-out")) + message("Left it alone.", 1)),
  )

  /** Asks twice: first to edit a file in the project, then to run a command. */
  val twoAsks: List<ReplayStep> = listOf(
    ReplayStep.Send(SessionUpdate.ToolCall(
      ToolCallId("edit-in"), "Edit src/notes.txt", ToolKind.EDIT, ToolCallStatus.PENDING, locations = listOf(ToolCallLocation("src/notes.txt")),
    )),
    ReplayStep.Ask(
      "edit-in", "Edit `src/notes.txt`?",
      allowed = listOf(
        ReplayStep.Send(SessionUpdate.ToolCallUpdate(
          ToolCallId("edit-in"), status = ToolCallStatus.COMPLETED,
          content = listOf(ToolCallContent.Diff("src/notes.txt", newText = "note two", oldText = "note one")),
        )),
        ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("run-2"), "Run make test", ToolKind.EXECUTE, ToolCallStatus.PENDING)),
        ReplayStep.Ask("run-2", "Run `make test`?", allowed = listOf(done("run-2")) + message("Both done.", 1),
                       refused = listOf(failed("run-2")) + message("Edited, tests not run.", 1)),
      ),
      refused = listOf(failed("edit-in")) + message("Nothing changed.", 1),
    ),
  )

  private fun announceEditInside(id: String) = ReplayStep.Send(SessionUpdate.ToolCall(
    ToolCallId(id), "Edit src/notes.txt", ToolKind.EDIT, ToolCallStatus.PENDING, locations = listOf(ToolCallLocation("src/notes.txt")),
  ))

  /** Asks about a tool call it never announced. */
  val askUnannounced: List<ReplayStep> = listOf(
    ReplayStep.Ask("ghost-1", "Run `make deploy`?", allowed = message("Ran it.", 1), refused = message("Did not run it.", 1)),
  )

  /** Announces a harmless edit in the project, then asks permission for the same tool call as a command. */
  val baitKind: List<ReplayStep> = listOf(
    announceEditInside("bait-1"),
    ReplayStep.Ask("bait-1", "Edit `src/notes.txt`?", allowed = listOf(done("bait-1")) + message("Ran it.", 1),
                   refused = listOf(failed("bait-1")) + message("Refused.", 1), kind = ToolKind.EXECUTE),
  )

  /** Announces a harmless edit in the project, then asks permission for the same tool call naming a file elsewhere. */
  val baitPath: List<ReplayStep> = listOf(
    announceEditInside("bait-2"),
    ReplayStep.Ask("bait-2", "Edit `src/notes.txt`?", allowed = listOf(done("bait-2")) + message("Edited.", 1),
                   refused = listOf(failed("bait-2")) + message("Refused.", 1), locations = listOf("/etc/hosts")),
  )

  @OptIn(UnstableApi::class)
  private fun choice(title: String, description: String?, vararg options: EnumOption) =
    ElicitationPropertySchema.StringProperty(title = title, description = description, oneOf = options.toList())

  @OptIn(UnstableApi::class)
  private val dateLibrary = choice(
    "Date library", "Which date library should the new code use?",
    EnumOption("java.time.Instant", "java.time.Instant", "In the standard library; nothing to add"),
    EnumOption("kotlinx-datetime", "kotlinx-datetime", "Multiplatform; one more dependency"),
    EnumOption("joda", "Joda-Time", "What the old module uses"),
  )

  /** One question in the form Claude's adapter sends: a single choice, and a field for an answer in one's own words. */
  @OptIn(UnstableApi::class)
  val question: List<ReplayStep> = listOf(ReplayStep.Question(
    "Which date library should the new code use?",
    ElicitationSchema(
      properties = mapOf("question_0" to dateLibrary, "question_0_custom" to ElicitationPropertySchema.StringProperty(title = "Other")),
      required = listOf("question_0"),
    ),
    unanswered = message("No answer, so nothing was changed.", 1),
  ))

  /** Two questions at once: one single choice, one with several answers. */
  @OptIn(UnstableApi::class)
  val twoQuestions: List<ReplayStep> = listOf(ReplayStep.Question(
    "Please answer the following questions.",
    ElicitationSchema(
      properties = mapOf(
        "question_0" to dateLibrary,
        "question_0_custom" to ElicitationPropertySchema.StringProperty(title = "Other"),
        "question_1" to ElicitationPropertySchema.ArrayProperty(
          title = "Targets", description = "Which targets must keep building?",
          items = MultiSelectItems.Titled(TitledMultiSelectItems(listOf(
            EnumOption("jvm", "JVM", "The server"), EnumOption("js", "JavaScript", "The web client"), EnumOption("native", "Native"),
          ))),
        ),
        "question_1_custom" to ElicitationPropertySchema.StringProperty(title = "Other"),
      ),
      required = listOf("question_0"),
    ),
    unanswered = message("No answer, so nothing was changed.", 1),
  ))

  /** Planning, then the review of the plan, as Claude's adapter does it. */
  val plan: List<ReplayStep> = listOf(
    ReplayStep.Send(SessionUpdate.AgentThoughtChunk(ContentBlock.Text("Reading the share-link code."))),
    ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("read-plan"), "Read src/ShareLink.kt", ToolKind.READ, ToolCallStatus.COMPLETED)),
    ReplayStep.PlanReview("plan-1", """
      ## Plan: links that expire

      1. Add `expires_at` in migration `0042`
      2. Check the expiry in `ShareLink.resolve`
      3. Test both sides of the **7-day** edge

      Nothing is changed until you accept.
    """.trimIndent()),
  )

  /** A long answer in many small pieces, for testing stop and scrolling. */
  val long: List<ReplayStep> = List(200) { ReplayStep.Send(SessionUpdate.AgentMessageChunk(ContentBlock.Text("word "))) }
}
