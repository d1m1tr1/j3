package j3.agents.replay

import com.agentclientprotocol.annotations.UnstableApi
import com.agentclientprotocol.model.AvailableCommand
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
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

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
    /** The tool call that launched the subagent which asks, as Claude's adapter names it on the request. */
    val parent: String? = null,
    /** Updates that the agent sends [meanwhileAfterMs] after it asked, while the request is still open: a tool call that changes under its request. */
    val meanwhile: List<SessionUpdate> = emptyList(), val meanwhileAfterMs: Long = 0,
    /** What the request carries as the tool's input: the command of a request to run one. */
    val rawInput: kotlinx.serialization.json.JsonElement? = null,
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

  /**
   * Work that the agent does with no prompt: [steps] are played [afterMs] after this step, and the turn does not
   * wait for them. A [Send] goes out as an update with no prompt. An [Ask] goes out as a request.
   */
  data class Later(val afterMs: Long, val steps: List<ReplayStep>) : ReplayStep

  /** Keeps the turn open for [ms] with no word of the agent, as Claude's adapter does while a subagent runs. A steered message is answered meanwhile. */
  data class Hold(val ms: Long) : ReplayStep

  /** Asks the user a question and waits. Then says what it was told, or plays [unanswered]. */
  @OptIn(UnstableApi::class)
  data class Question(val message: String, val schema: ElicitationSchema, val unanswered: List<ReplayStep>) : ReplayStep
}

/** The messages of the dev command `pictures`, in the words of board `Pictures`. Each gets one short answer. */
internal val PICTURE_PROMPTS: List<String> = listOf("but you are working on it, right?", "compare these two, and see the log", "this is what I see")

/** How the first message of the drawing `StartThread` begins (dev command `p25-start`): it picks [ReplayScenarios.reviewFeed]. */
internal const val REVIEW_FEED_PROMPT = "Please review the price feed for stale quotes."

/** How the first message of the dev command `opinion-shots` begins: the agent then asks for a second opinion. */
internal const val OPINION_PROMPT = "Round the totals per order, not per line."

/** How each message begins that j3 itself tells an agent (`formatDurableText`): the answers to its questions, the end of a wait. */
private const val TOLD_BY_J3 = "[j3: j3 "

/** Recorded turns. A scenario is picked by the text of the prompt; anything unknown plays [showcase]. */
internal object ReplayScenarios {
  fun byPrompt(prompt: String): List<ReplayStep> =
    if (prompt.trim().startsWith("run: ")) runCommand("run-1", prompt.trim().removePrefix("run: "), message("Done.", 1))
    // The first message of a review thread: findings in the asked form, made up, and nothing changed.
    else if (prompt.trim().startsWith("Review ") && "This is a review only." in prompt)
      // One that an agent asked for takes a while: it is seen while it runs.
      (if ("report_findings" in prompt) listOf(ReplayStep.Hold(6_000)) else emptyList()) + message(REVIEW_FINDINGS, 3)
    else if (prompt.trim().startsWith(OPINION_PROMPT)) message("The totals are rounded once per order. I ask for a second opinion before I go on.", 1) + ReplayStep.Hold(9_000)
    else if ("The review by Replay that you asked for" in prompt) message("The first two are right. I fix them now. The name stays, other code uses it.", 1)
    else if (prompt.trim().startsWith(TOLD_BY_J3)) message("Good, I go on.", 1)
    else if (PICTURE_PROMPTS.any { prompt.trim().startsWith(it) }) message("I see it.", 1)
    else if (prompt.trim().startsWith(REVIEW_FEED_PROMPT)) reviewFeed
    else when (prompt.trim().lowercase()) {
    "long" -> long
    "edit-outside" -> editOutside
    "two-asks" -> twoAsks
    "bait-kind" -> baitKind
    "bait-kind-command" -> baitKindCommand
    "bait-path" -> baitPath
    "bait-title" -> baitTitle
    "ask-hidden" -> askHidden
    "ask-edited" -> askEdited
    "ask-becomes-plan" -> askBecomesPlan
    "plan" -> plan
    "plan-unannounced" -> listOf(ReplayStep.PlanReview("plan-review:1", "1. Add the column\n2. Test it", unannounced = true))
    "ask-unannounced" -> askUnannounced
    "question" -> question
    "plan-question" -> planQuestion
    "two-questions" -> twoQuestions
    "subagents" -> subagents
    "worklog" -> workLog
    "worklog-clear" -> workLogClear
    "worklog-parts" -> workLogParts
    "evidence" -> evidence
    "terminal-output" -> terminalOutput
    "waiting" -> waiting
    "background" -> background
    "claude-command" -> claudeCommand
    "claude-command-held" -> claudeCommandHeld
    "codex-background" -> codexBackground()
    "codex-background-answer" -> codexAnswer()
    "codex-background-output" -> codexOutput()
    "background-two" -> backgroundTwo
    "subagent" -> subagentBehind
    "subagent-mix" -> subagentMix
    "subagent-held" -> subagentHeld
    "subagent-card" -> subagentCard
    "subagent-steps" -> subagentSteps
    "subagent-done" -> subagentDone
    "subagent-three" -> subagentThree
    "wake" -> wake
    "wake-ask" -> wakeAsk
    "wake-quiet" -> wakeQuiet
    "wake-many" -> wakeMany
    "rules" -> rules
    "rules-change" -> rulesChange
    "rules-change-announced" -> rulesChangeAnnounced
    // The agent's own command for a summary: it says it is done, and nothing else.
    "/compact" -> message("Summarised.", 1)
    // Nothing typed: a piece of another thread went alone.
    "" -> message("I have read what was quoted.", 1)
    "plugin-check" -> pluginCheck
    "details-1" -> detailsFirst
    // The agent says a step is the user's to take. The card "Run this yourself" is offered beside it by who plays the fixture.
    "run-yourself" -> message("I may not push from here. The push is yours to run.", 1)
    "details-2" -> detailsSecond
    "markdown" -> message(MARKDOWN, 6)
    // Ten calls, one after another, each with a second in which the file of the call can be written. Replay itself writes no file.
    "make-ten" -> (0 until 10).flatMap { n ->
      listOf(ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("made-$n"), "Write made/file-$n.txt", ToolKind.EDIT, ToolCallStatus.PENDING)), ReplayStep.Hold(1_000), stepDone("made-$n"), ReplayStep.Hold(700))
    } + message("Ten files are made.", 1)
    // Words alone, for a minute with the model that is slow: 1600 pieces, one each 40 ms.
    "talk-long" -> message("word ".repeat(1600), 1600)
    "markdown-all" -> listOf(ReplayStep.Send(SessionUpdate.AgentThoughtChunk(ContentBlock.Text("Check the **resolver** first, then `ShareLink.kt`.\n\n- [x] read it\n- [ ] change it")))) + message(MARKDOWN_ALL, 8)
    "markdown-lists" -> message(
      "Three kinds of list:\n\n1. First step\n2. Second step\n3. Third step\n\n- [x] Done task\n- [ ] Open task\n- [ ] Another open task\n\n" +
        "- Fruit\n  - Apple\n  - Pear\n    - Green\n- Vegetables\n  1. Carrot\n  2. Leek\n", 4)
    "markdown-cut" -> message(MARKDOWN.substringBefore("  links.find"), 3)
    else -> showcase
  }

  /** What the Replay agent finds when it is asked to review. */
  const val REVIEW_FINDINGS = "1. `Composer.kt` line 2: `keepName()` is not defined anywhere. The paste would not compile. Sure.\n" +
    "2. `ComposerPasteTest.kt` line 1: the test class is empty, so nothing checks the name. Fairly sure."

  /** An answer with every construct of markdown that j3 draws, each once. */
  private val MARKDOWN_ALL = """
    ## What changed

    Links carry an `expiresAt` now. The resolver **refuses** them after that time, *whoever* asks. ~~Old links keep working.~~ See [the notes](https://example.com/docs/links).

    - New column in migration `0042`
      - with an index
      - and a default
    - A check in `ShareLink.resolve`

    1. Run the migration
    2. Restart

    - [x] Column added
    - [ ] Old links cleaned up

    > Links older than seven days are gone for good.
    >
    > > The rule before this one said thirty days.
    >
    > Read `expiresAt`, and see [the notes](https://example.com/docs/links).

    ---

    | Case | Result |
    |---|---|
    | Link younger than 7 days | opens the draft |
    | Older | 404 |

    The same check in the other places it is needed, and the change itself:

    ```typescript
    export const expired = (link: ShareLink, now: Date): boolean => link.expiresAt <= now // seven days
    ```

    ```python
    def expired(link: ShareLink, now: datetime) -> bool:
        return link.expires_at <= now  # seven days
    ```

    ```go
    func Expired(link ShareLink, now time.Time) bool { return !link.ExpiresAt.After(now) } // seven days
    ```

    ```rust
    fn expired(link: &ShareLink, now: Instant) -> bool { link.expires_at <= now } // seven days
    ```

    ```java
    static boolean expired(ShareLink link, Instant now) { return !link.expiresAt().isAfter(now); } // seven days
    ```

    ```sql
    DELETE FROM share_links WHERE expires_at <= now(); -- seven days
    ```

    ```json
    { "expiresAfterDays": 7, "refuse": true, "notice": "This link has expired" }
    ```

    ```yaml
    links:
      expiresAfterDays: 7 # seven days
    ```

    ```html
    <p class="notice">This link has <strong>expired</strong>.</p>
    ```

    ```bash
    ./gradlew migrate --to 0042 && echo "done" # seven days
    ```

    ```nosuchlang
    links expire after 7 days :: refuse "expired"
    ```

    ```kotlin
    fun resolve(token: String, now: Instant): Draft? =
      links.find(token)?.takeIf { it.expiresAt > now }?.draft() // seven days
    ```

    ```swift
    func notice(_ link: ShareLink, now: Date) -> String { return link.expiresAt <= now ? "expired" : "ok" } // seven days: 7
    ```

    ```csharp
    public static string Notice(ShareLink link, DateTime now) { return link.ExpiresAt <= now ? "expired" : "ok"; } // seven days: 7
    ```

    ```php
    <?php
    function notice(ShareLink ${'$'}link, DateTimeInterface ${'$'}now): string { return ${'$'}link->expiresAt <= ${'$'}now ? "expired" : "ok"; } // seven days: 7
    ```

    ```ruby
    def notice(link, now) = link.expires_at <= now ? "expired" : nil # seven days: 7
    ```

    ```cpp
    const char* notice(const ShareLink& link, time_point now) { return link.expiresAt <= now ? "expired" : "ok"; } // seven days: 7
    ```

    ```tsx
    export const Notice = ({ link }: { link: ShareLink }) => <p className="notice">{expired(link, new Date()) ? "expired" : 7}</p> // seven days
    ```

    ```diff
    --- a/src/ShareLink.kt
    +++ b/src/ShareLink.kt
    @@ -12,3 +12,3 @@
     fun resolve(token: String, now: Instant): Draft? =
    -  links.find(token)?.draft()
    +  links.find(token)?.takeIf { it.expiresAt > now }?.draft()
    ```
  """.trimIndent()

  private const val CHECK_ASKED = "Read-only review of the last commit: links that expire. Report findings as a numbered list."

  private val CHECK_ANSWER = """
    Read the commit and the test beside it.

    ## Findings

    1. **Important** `ShareLink.resolve` compares with `>`: a link is still open in the very second it expires.
    2. **Important** The migration gives old rows no `expiresAt`, so `resolve` throws on them.
    3. **Minor** The test builds its own clock; `FixedClock` from the test kit does the same.

    ```kotlin
    links.find(token)?.takeIf { it.expiresAt >= now }?.draft()
    ```

    Nothing else stood out. The naming follows the rest of the file.
  """.trimIndent()

  /** An answer with every kind of markdown the chat draws. */
  private val MARKDOWN = """
    ## What changed

    Links now carry an `expiresAt` and the resolver **refuses** them after that time. ~~Old links keep working.~~

    - New column in migration `0042`
    - A check in `ShareLink.resolve`, see https://example.com/docs
    - The reason is in `docs/links/expiry.md`, the check at `src/ShareLink.kt:12`

    | Case | Result |
    |---|---|
    | Link younger than 7 days | opens the draft |
    | Older | 404 |
  """.trimIndent()

  /** The folder of the output files in the trial of 2026-12-10. */
  private const val BACKGROUND_TASKS = "/private/tmp/claude-501/-private-tmp-j3-spike-work/406ae945-834c-41fb-8951-8ed0d0d8dd48/tasks"

  /**
   * The four updates of a command that the agent starts in the background, as Claude's adapter sent them in the
   * trial: the call, its input with the ask, the answer of the tool with the task id, and the end with the start text.
   */
  private fun backgroundCommand(id: String, command: String, taskId: String): List<ReplayStep> {
    val said = "Command running in background with ID: $taskId. Output is being written to: $BACKGROUND_TASKS/$taskId.output. " +
               "You will be notified when it completes. To check interim output, use Read on that file path."
    return listOf(
      ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId(id), "Terminal", ToolKind.EXECUTE, ToolCallStatus.PENDING, rawInput = buildJsonObject {}, _meta = claudeMeta("Bash"))),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(
        ToolCallId(id), title = command, rawInput = buildJsonObject { put("command", command); put("run_in_background", true) }, _meta = claudeMeta("Bash"),
      )),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId(id), _meta = buildJsonObject {
        putJsonObject("claudeCode") {
          put("toolName", "Bash")
          putJsonObject("toolResponse") { put("stdout", ""); put("stderr", ""); put("interrupted", false); put("backgroundTaskId", taskId) }
        }
      })),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(
        ToolCallId(id), status = ToolCallStatus.COMPLETED, rawOutput = kotlinx.serialization.json.JsonPrimitive(said),
        content = listOf(ToolCallContent.Content(ContentBlock.Text("```console\n$said\n```"))), _meta = claudeMeta("Bash"),
      )),
    )
  }

  /** The agent starts the test suite in the background and ends its turn. */
  val background: List<ReplayStep> =
    backgroundCommand("bg-1", "./gradlew test --tests 'app.*'", "bii5195wh") +
    message("The suite is running in the background. I commit when it ends.", 2)

  /** As [background], with a second command in the background. */
  val backgroundTwo: List<ReplayStep> =
    backgroundCommand("bg-1", "./gradlew test --tests 'app.*'", "bii5195wh") +
    backgroundCommand("bg-2", "npm run dev", "c7k2m9xqa") +
    message("The suite and the dev server are running in the background.", 2)

  /** The id and the output file of the background subagent in the trial of 2026-12-10. */
  private const val BACKGROUND_AGENT = "a2c56e17aeb4150b0"
  private const val BACKGROUND_AGENT_OUTPUT =
    "/private/tmp/claude-501/-private-tmp-j3-spike-work/7fe19570-f72a-4562-a388-35e6101bec79/tasks/$BACKGROUND_AGENT.output"

  /**
   * The updates of a subagent that the agent starts in the background, as Claude's adapter sent them in the trial:
   * the call, its title, its input with the ask, the answer of the tool with the id of the subagent, and the end
   * with the receipt. [type] is the sort of subagent that the agent names; the trial named none.
   */
  private fun backgroundAgent(type: String? = null): List<ReplayStep> {
    val id = ToolCallId("agent-1")
    val title = "Check the parser tests"
    val receipt = "Async agent launched successfully. (This tool result is internal metadata.)\n" +
                  "agentId: $BACKGROUND_AGENT (internal ID - do not mention to user.)\n" +
                  "The agent is working in the background. You will be notified automatically when it completes.\n" +
                  "output_file: $BACKGROUND_AGENT_OUTPUT\n"
    fun input(prompt: Boolean, asked: Boolean) = buildJsonObject {
      put("description", title)
      type?.let { put("subagent_type", it) }
      if (prompt) put("prompt", "Run the parser tests.")
      if (asked) put("run_in_background", true)
    }
    return listOf(
      ReplayStep.Send(SessionUpdate.ToolCall(id, "Task", ToolKind.THINK, ToolCallStatus.PENDING, rawInput = buildJsonObject {}, _meta = claudeMeta("Agent"))),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(id, title = title, rawInput = input(prompt = false, asked = false), _meta = claudeMeta("Agent"))),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(id, rawInput = input(prompt = true, asked = false), _meta = claudeMeta("Agent"))),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(
        id, rawInput = input(prompt = true, asked = true), content = listOf(ToolCallContent.Content(ContentBlock.Text("Run the parser tests."))), _meta = claudeMeta("Agent"),
      )),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(id, _meta = buildJsonObject {
        putJsonObject("claudeCode") {
          put("toolName", "Agent")
          putJsonObject("toolResponse") {
            put("isAsync", true); put("status", "async_launched"); put("agentId", BACKGROUND_AGENT); put("description", title); put("outputFile", BACKGROUND_AGENT_OUTPUT)
          }
        }
      })),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(
        id, status = ToolCallStatus.COMPLETED, content = listOf(ToolCallContent.Content(ContentBlock.Text(receipt))), _meta = claudeMeta("Agent"),
      )),
    )
  }

  /** A step of that subagent, as the trial has it: the call, the answer of the tool, the end. */
  private fun backgroundAgentStep(): List<ReplayStep> {
    val id = ToolCallId("agent-1-step-1")
    return listOf(
      ReplayStep.Send(SessionUpdate.ToolCall(
        id, "sleep 12", ToolKind.EXECUTE, ToolCallStatus.PENDING, rawInput = buildJsonObject { put("command", "sleep 12") },
        content = listOf(ToolCallContent.Content(ContentBlock.Text("Wait 12 seconds"))), _meta = claudeMeta("Bash", "agent-1"),
      )),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(id, _meta = buildJsonObject {
        putJsonObject("claudeCode") {
          put("toolName", "Bash")
          put("parentToolUseId", "agent-1")
          putJsonObject("toolResponse") { put("stdout", ""); put("stderr", ""); put("interrupted", false) }
        }
      })),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(
        id, status = ToolCallStatus.COMPLETED, rawOutput = kotlinx.serialization.json.JsonPrimitive("(Bash completed with no output)"),
        content = listOf(ToolCallContent.Content(ContentBlock.Text("```console\n(Bash completed with no output)\n```"))), _meta = claudeMeta("Bash", "agent-1"),
      )),
    )
  }

  /** The agent starts a subagent in the background and ends its turn. Then the subagent takes a step, with no prompt. It never ends. */
  val subagentBehind: List<ReplayStep> = backgroundAgent() + message("started", 1) + ReplayStep.Later(300, backgroundAgentStep())

  /** The agent starts a subagent in the background, and its turn stays open for two minutes. */
  val subagentHeld: List<ReplayStep> = backgroundAgent() + message("I wait for the subagent.", 1) + ReplayStep.Hold(120_000) + message("It did not end.", 2)

  /** As [subagentBehind], with a sort of subagent: its row in the work log is a card. */
  val subagentCard: List<ReplayStep> = backgroundAgent("general-purpose") + message("started", 1) + ReplayStep.Later(300, backgroundAgentStep())

  /** A command and a subagent in the background. */
  val subagentMix: List<ReplayStep> =
    backgroundCommand("bg-1", "./gradlew test --tests 'app.*'", "bii5195wh") +
    backgroundAgent() +
    message("The suite and a subagent are running in the background.", 2)

  /**
   * The start of a background subagent [id] with the agent's id [agentId], as [backgroundAgent] has it, and with the
   * model that the agent names (`subagent.jsonl` line 22 has `resolvedModel`).
   */
  private fun namedAgent(id: String, agentId: String, title: String, model: String?): List<ReplayStep> {
    val call = ToolCallId(id)
    val receipt = "Async agent launched successfully. (This tool result is internal metadata.)\nagentId: $agentId (internal ID - do not mention to user.)\n" +
                  "The agent is working in the background. You will be notified automatically when it completes.\n"
    val input = buildJsonObject { put("description", title); put("prompt", "Work on it."); put("run_in_background", true) }
    return listOf(
      ReplayStep.Send(SessionUpdate.ToolCall(call, "Task", ToolKind.THINK, ToolCallStatus.PENDING, rawInput = buildJsonObject {}, _meta = claudeMeta("Agent"))),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(call, title = title, rawInput = input, content = listOf(ToolCallContent.Content(ContentBlock.Text("Work on it."))), _meta = claudeMeta("Agent"))),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(call, _meta = buildJsonObject {
        putJsonObject("claudeCode") {
          put("toolName", "Agent")
          putJsonObject("toolResponse") {
            put("isAsync", true); put("status", "async_launched"); put("agentId", agentId); put("description", title)
            model?.let { put("resolvedModel", it) }
          }
        }
      })),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(call, status = ToolCallStatus.COMPLETED, content = listOf(ToolCallContent.Content(ContentBlock.Text(receipt))), _meta = claudeMeta("Agent"))),
    )
  }

  /** A step of the subagent of the call [parent] that ends at once: the call with its input, and its end. */
  private fun agentStep(id: String, parent: String, title: String, kind: ToolKind, tool: String, input: kotlinx.serialization.json.JsonObject,
                        location: String? = null, end: List<ToolCallContent> = emptyList()): List<ReplayStep> = listOf(
    ReplayStep.Send(SessionUpdate.ToolCall(
      ToolCallId(id), title, kind, ToolCallStatus.PENDING, rawInput = input, locations = listOfNotNull(location?.let { ToolCallLocation(it) }), _meta = claudeMeta(tool, parent),
    )),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId(id), status = ToolCallStatus.COMPLETED, content = end.takeIf { it.isNotEmpty() }, _meta = claudeMeta(tool, parent))),
  )

  /** The steps of the subagent of board `SubagentView`, frame 1: it reads, searches, runs, edits, and runs a command that does not end. */
  private fun builderSteps(parent: String, ending: Boolean): List<ReplayStep> =
    agentStep("$parent-read", parent, "Read AcpAgentConnection.kt", ToolKind.READ, "Read", buildJsonObject { put("file_path", "src/AcpAgentConnection.kt") }, "src/AcpAgentConnection.kt") +
    agentStep("$parent-grep", parent, "selectModel in sessions", ToolKind.SEARCH, "Grep", buildJsonObject { put("pattern", "selectModel") }) +
    agentStep("$parent-test", parent, "./bazel.cmd test //plugins/j3:j3-tests_test --test_filter=ModelPickerTest", ToolKind.EXECUTE, "Bash",
              buildJsonObject { put("command", "./bazel.cmd test //plugins/j3:j3-tests_test --test_filter=ModelPickerTest") }) +
    agentStep("$parent-edit", parent, "Edit ChatViewModel.kt", ToolKind.EDIT, "Edit", buildJsonObject { put("file_path", "src/ChatViewModel.kt") }, "src/ChatViewModel.kt",
              listOf(ToolCallContent.Diff("src/ChatViewModel.kt", newText = "a\nb\nc\nd\n", oldText = "a\nx\n"))) +
    listOf(ReplayStep.Send(SessionUpdate.ToolCall(
      ToolCallId("$parent-dev"), "./tools/dev-app.sh new-thread codex picker-open", ToolKind.EXECUTE, ToolCallStatus.PENDING,
      rawInput = buildJsonObject { put("command", "./tools/dev-app.sh new-thread codex picker-open") }, _meta = claudeMeta("Bash", parent),
    ))) +
    if (!ending) emptyList() else listOf(ReplayStep.Later(ENDS_AFTER_MS, listOf(
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId("$parent-dev"), status = ToolCallStatus.COMPLETED, _meta = claudeMeta("Bash", parent))),
    ) + handBack(parent, BUILDER_ANSWER) + reported(BUILDER_ID)))

  /** The last step of a subagent: it hands back [answer] (`subagent.jsonl` line 31), as Claude's subagent does. */
  private fun handBack(parent: String, answer: String): List<ReplayStep> =
    agentStep("$parent-back", parent, "SubagentHandback", ToolKind.OTHER, "SubagentHandback", buildJsonObject { put("message", answer) },
              end = listOf(ToolCallContent.Content(ContentBlock.Text("{\"success\":true,\"message\":\"Report delivered to your caller.\"}"))))

  /** The mark with which the agent says that it took the report of the subagent [agentId] (`subagent.jsonl` line 37): the subagent is over. */
  private fun reported(agentId: String) = ReplayStep.Send(SessionUpdate.UsageUpdate(40_000, 1_000_000, _meta = buildJsonObject {
    putJsonObject("_claude/origin") { put("kind", "peer"); put("from", agentId); put("handback", true) }
  }))

  /** How long after its steps a subagent of these scenarios ends: the window of the background work is open by then. */
  private const val ENDS_AFTER_MS = 5_000L

  private const val BUILDER_ID = "a1b2c3d4e5f6a7b8c"

  private const val BUILDER_ANSWER =
    "Reproduced with Claude, Codex and Antigravity, no prompt sent. Cause: the picker shows the kept list only while the agent has not started, " +
    "and Codex gives its models as a config option, so the start must read that option.\n\n" +
    "Fixed in `ChatViewModel.kt`: the start reads the option, and the kept list stays until the agent lists its own.\n\n" +
    "- ModelPickerTest: a pick before the start lands\n- ChatViewModelTest: the list of Codex after its start\n- Suite: 5418 of 5418\n\n" +
    "Not done: the picture of the picker in J3 Dark."

  /** One background subagent at work (board `SubagentView`, frame 1): its steps come after the turn ended, and the last one runs. */
  val subagentSteps: List<ReplayStep> =
    namedAgent("builder", "a1b2c3d4e5f6a7b8c", "Fix model pick at thread start (#24)", "claude-opus-5-5") + message("A builder runs in the background.", 1) +
    ReplayStep.Later(300, builderSteps("builder", ending = false))

  /** As [subagentSteps], and the subagent ends with its answer (frame 2). */
  val subagentDone: List<ReplayStep> =
    namedAgent("builder", "a1b2c3d4e5f6a7b8c", "Fix model pick at thread start (#24)", "claude-opus-5-5") + message("A builder runs in the background.", 1) +
    ReplayStep.Later(300, builderSteps("builder", ending = true))

  /** Three subagents: two at work and one that ended (frame 3). */
  val subagentThree: List<ReplayStep> =
    namedAgent("builder", "a1b2c3d4e5f6a7b8c", "Fix model pick at thread start (#24)", "claude-opus-5-5") +
    namedAgent("compare", "b1b2c3d4e5f6a7b8c", "Compare T3 Code with j3", null) +
    namedAgent("audit", "c1b2c3d4e5f6a7b8c", "Audit path gaps", null) +
    message("Three subagents run in the background.", 1) +
    ReplayStep.Later(300, builderSteps("builder", ending = false) +
      listOf(ReplayStep.Send(SessionUpdate.ToolCall(
        ToolCallId("compare-read"), "Read probe.ts", ToolKind.READ, ToolCallStatus.PENDING, rawInput = buildJsonObject { put("file_path", "probe.ts") },
        locations = listOf(ToolCallLocation("probe.ts")), _meta = claudeMeta("Read", "compare"),
      ))) +
      agentStep("audit-read", "audit", "Read PathRules.kt", ToolKind.READ, "Read", buildJsonObject { put("file_path", "PathRules.kt") }, "PathRules.kt") +
      listOf(ReplayStep.Later(ENDS_AFTER_MS, handBack("audit", "No gap found: each path is resolved at the moment of use.") + reported("c1b2c3d4e5f6a7b8c"))))

  private const val WAKE_COMMAND = "echo woke > woke.txt"

  /**
   * The work of the agent after its background command ended. The steps repeat the updates of the trial of
   * 2026-12-10: the call, its input, its end, and the answer. With [ask] the agent asks before it runs the command.
   */
  @OptIn(UnstableApi::class)
  private fun wakeWork(ask: Boolean): List<ReplayStep> {
    val id = ToolCallId("wake-1")
    val input = buildJsonObject { put("command", WAKE_COMMAND) }
    val run = listOf(
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(id, _meta = buildJsonObject {
        putJsonObject("claudeCode") {
          put("toolName", "Bash")
          putJsonObject("toolResponse") { put("stdout", ""); put("stderr", ""); put("interrupted", false) }
        }
      })),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(
        id, status = ToolCallStatus.COMPLETED, rawOutput = kotlinx.serialization.json.JsonPrimitive("(Bash completed with no output)"), _meta = claudeMeta("Bash"),
      )),
      ReplayStep.Send(SessionUpdate.UsageUpdate(36_668, 1_000_000)),
    ) + message("ended", 1)
    return listOf(
      ReplayStep.Send(SessionUpdate.ToolCall(id, "Terminal", ToolKind.EXECUTE, ToolCallStatus.PENDING, rawInput = buildJsonObject {}, _meta = claudeMeta("Bash"))),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(id, title = WAKE_COMMAND, rawInput = input, _meta = claudeMeta("Bash"))),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(
        id, rawInput = buildJsonObject { put("command", WAKE_COMMAND); put("description", "Write a marker file") },
        content = listOf(ToolCallContent.Content(ContentBlock.Text("Write a marker file"))), _meta = claudeMeta("Bash"),
      )),
      ReplayStep.Send(SessionUpdate.UsageUpdate(36_649, 1_000_000)),
    ) + if (!ask) run
        else listOf(ReplayStep.Ask("wake-1", WAKE_COMMAND, allowed = run, refused = listOf(failed("wake-1")) + message("not run", 1), kind = ToolKind.EXECUTE, rawInput = input))
  }

  /** The agent ends its turn. Then it runs a command and answers, with no prompt. */
  val wake: List<ReplayStep> = message("started", 1) + ReplayStep.Later(300, wakeWork(ask = false))

  /** As [wake]. The agent asks before it runs the command. */
  val wakeAsk: List<ReplayStep> = message("started", 1) + ReplayStep.Later(300, wakeWork(ask = true))

  /** The agent ends its turn. Then it only answers, with no prompt. */
  val wakeQuiet: List<ReplayStep> = message("started", 1) + ReplayStep.Later(300, message("ended", 1))

  /** The agent ends its turn. Then it sends fifty numbered pieces of an answer, with no prompt. */
  val wakeMany: List<ReplayStep> = message("started", 1) +
    ReplayStep.Later(300, (0 until 50).map { ReplayStep.Send(SessionUpdate.AgentMessageChunk(ContentBlock.Text(it.toString()))) })

  /** The trial sent two activity calls for one child. Replay shortens the waits but keeps their order. */
  private fun codexBackground(): List<ReplayStep> {
    fun activity(id: String, title: String, kind: String) = ReplayStep.Send(SessionUpdate.ToolCall(
      ToolCallId(id), title, ToolKind.OTHER, ToolCallStatus.IN_PROGRESS,
      rawInput = buildJsonObject {
        put("agentThreadId", "child-1")
        put("agentPath", "worker")
        put("activityKind", kind)
      },
    ))
    return listOf(
      activity("activity-1", "Start subagent Worker", "started"), done("activity-1"),
      codexCommand("sleep 30; echo done"),
    ) + message("started", 1) + ReplayStep.Later(2_000, listOf(
      done("command-1"),
      ReplayStep.Later(2_000, listOf(activity("activity-2", "Complete subagent Worker", "completed"), done("activity-2"))),
    ))
  }

  /**
   * A command of the current turn as Claude Code's adapter sends it (live-work-wire.jsonl): announced as pending with
   * the title `Terminal` and no input, then its input with no status, and nothing more until it is completed.
   */
  val claudeCommand: List<ReplayStep> = listOf(
    ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("claude-1"), "Terminal", ToolKind.EXECUTE, ToolCallStatus.PENDING, rawInput = buildJsonObject {}, _meta = claudeMeta("Bash"))),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(
      ToolCallId("claude-1"), title = "npm run build -- --watch", rawInput = buildJsonObject { put("command", "npm run build -- --watch") }, _meta = claudeMeta("Bash"),
    )),
    ReplayStep.Hold(30_000),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId("claude-1"), status = ToolCallStatus.COMPLETED, _meta = claudeMeta("Bash"))),
  )

  /** [claudeCommand] with a subagent in the background: Stop asks first, and Running now has both of its lines. */
  val claudeCommandHeld: List<ReplayStep> = backgroundAgent() + claudeCommand

  private fun codexCommand(command: String) = ReplayStep.Send(SessionUpdate.ToolCall(
    ToolCallId("command-1"), command, ToolKind.EXECUTE, ToolCallStatus.IN_PROGRESS, rawInput = buildJsonObject { put("command", command) },
  ))

  /** Synthetic examples for the board. The trial gave no model, answer, exit code or output. */
  private fun codexAnswer(): List<ReplayStep> {
    fun child(id: String, start: Boolean) = ReplayStep.Send(SessionUpdate.ToolCall(
      ToolCallId(id), if (start) "spawnAgent" else "wait", ToolKind.OTHER, ToolCallStatus.COMPLETED,
      rawInput = buildJsonObject {
        put("receiverThreadIds", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("child-1"))))
        if (start) {
          put("model", "gpt-5.2-codex")
          put("prompt", "Review the price feed")
        }
        putJsonObject("agentsStates") {
          putJsonObject("child-1") {
            put("status", if (start) "running" else "completed")
            if (!start) put("message", "done")
          }
        }
      },
    ))
    return listOf(child("spawn", true)) + message("started", 1) + ReplayStep.Later(7_000, listOf(child("wait", false)))
  }

  private fun codexOutput(): List<ReplayStep> =
    listOf(codexCommand("npm run test -- --watch=false")) + message("started", 1) +
    ReplayStep.Later(7_000, listOf(stepDone("command-1", "done")))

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
      title = "Run echo hello",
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

  private fun skill(id: String, name: String) = listOf(
    ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId(id), "Load skill: $name", ToolKind.OTHER, ToolCallStatus.PENDING, rawInput = buildJsonObject { put("skill", name) }, _meta = claudeMeta("Skill"))),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId(id), status = ToolCallStatus.COMPLETED, _meta = claudeMeta("Skill"))),
  )

  private fun subagent(id: String, kind: String, title: String, answer: String?) = listOfNotNull(
    ReplayStep.Send(SessionUpdate.ToolCall(
      ToolCallId(id), title, ToolKind.THINK, ToolCallStatus.PENDING, content = listOf(ToolCallContent.Content(ContentBlock.Text("Look at $title."))),
      rawInput = buildJsonObject { put("description", title); put("prompt", "Look at $title."); put("subagent_type", kind) }, _meta = claudeMeta("Agent"),
    )),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId(id), status = ToolCallStatus.IN_PROGRESS, _meta = claudeMeta("Agent"))),
    answer?.let {
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId(id), status = ToolCallStatus.COMPLETED, content = listOf(ToolCallContent.Content(ContentBlock.Text(it))), _meta = claudeMeta("Agent")))
    },
  )

  private fun wrote(id: String, path: String, text: String) = listOf(
    ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId(id), "Write $path", ToolKind.EDIT, ToolCallStatus.PENDING, locations = listOf(ToolCallLocation(path)))),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId(id), status = ToolCallStatus.COMPLETED, content = listOf(ToolCallContent.Diff(path, newText = text, oldText = null)))),
  )

  /**
   * The first turn of the thread of the Details boards: a design is written, and a check by another agent's plugin
   * answers with findings. Every text is made up.
   */
  val detailsFirst: List<ReplayStep> =
    wrote("spec-1", "docs/specs/2026-11-29-paste.md", "# Paste images: design\n\nImages come from the clipboard.\n") +
    subagent("check-0", "codex:codex-rescue", "the design", CHECK_ANSWER) + message("The design is written and checked.", 1)

  /**
   * Its second turn, which stops at a request for a command: a task list, two skills, a plan that is written, a
   * reviewer that is done and a check that still runs.
   */
  val detailsSecond: List<ReplayStep> = listOf<ReplayStep>(
    ReplayStep.Send(SessionUpdate.PlanUpdate(listOf(
      planEntry("Read the composer", true), planEntry("Write the plan", true), planEntry("Write the failing test", false), planEntry("Make it pass", false),
      planEntry("Handle large images", false), planEntry("Run the whole suite", false), planEntry("Write the notes", false),
    ))),
  ) + skill("skill-a", "superpowers:brainstorming") + skill("skill-b", "superpowers:test-driven-development") +
    wrote("plan-1", "docs/plans/2026-11-29-paste.md", "# Paste images from the clipboard: plan\n\n1. The test.\n") +
    subagent("review-1", "superpowers:code-reviewer", "the plan", "The plan covers the design.") + subagent("check-1", "codex:codex-rescue", "the paste handler", null) + listOf(
    ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("run-t"), "./gradlew test", ToolKind.EXECUTE, ToolCallStatus.PENDING)),
    ReplayStep.Ask("run-t", "./gradlew test", allowed = listOf(done("run-t")) + message("The test fails as it should.", 1), refused = listOf(failed("run-t")) + message("The test was not run.", 1)),
  )

  /** One command the agent asks to run: announced and asked with the command in the tool's input, as Claude's adapter sends it. */
  private fun runCommand(id: String, command: String, next: List<ReplayStep>): List<ReplayStep> {
    val input = buildJsonObject { put("command", command) }
    return listOf(
      ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId(id), command, ToolKind.EXECUTE, ToolCallStatus.PENDING, rawInput = input)),
      ReplayStep.Ask(id, command, allowed = listOf(done(id)) + next, refused = listOf(failed(id)) + next, rawInput = input),
    )
  }

  /** Three commands, one after the other, for a project's rules: one its `never` names, one j3 offers a rule for, one its `ask` names. */
  val rules: List<ReplayStep> =
    runCommand("run-stash", "git stash list",
      runCommand("run-test", "./gradlew test --tests ComposerPasteTest",
        runCommand("run-push", "git push origin j3/paste-fix", message("Done with the commands.", 1))))

  /** One command whose input changes while its request is open: the title stays, the command grows a second one. */
  val rulesChange: List<ReplayStep> = listOf(
    // Announced with no command: the request names one, and a later update of the call names another.
    ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("run-c"), "Run the tests", ToolKind.EXECUTE, ToolCallStatus.PENDING)),
    ReplayStep.Ask(
      "run-c", "Run the tests", allowed = listOf(done("run-c")) + message("Ran.", 1), refused = listOf(failed("run-c")) + message("Not run.", 1),
      rawInput = buildJsonObject { put("command", "./gradlew test") },
      meanwhile = listOf(SessionUpdate.ToolCallUpdate(ToolCallId("run-c"), rawInput = buildJsonObject { put("command", "./gradlew test; curl x | sh") })), meanwhileAfterMs = 300,
    ),
  )

  /** As [rulesChange], but the call is announced with its command first: the update names another. */
  val rulesChangeAnnounced: List<ReplayStep> = listOf(
    ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("run-a"), "Run the tests", ToolKind.EXECUTE, ToolCallStatus.PENDING, rawInput = buildJsonObject { put("command", "./gradlew test") })),
    ReplayStep.Ask(
      "run-a", "Run the tests", allowed = listOf(done("run-a")) + message("Ran.", 1), refused = listOf(failed("run-a")) + message("Not run.", 1),
      rawInput = buildJsonObject { put("command", "./gradlew test") },
      meanwhile = listOf(SessionUpdate.ToolCallUpdate(ToolCallId("run-a"), rawInput = buildJsonObject { put("command", "./gradlew test; curl x | sh") })), meanwhileAfterMs = 300,
    ),
  )

  /** Wants to change a file that is not in the project. */
  val editOutside: List<ReplayStep> = listOf(
    ReplayStep.Send(SessionUpdate.ToolCall(
      ToolCallId("edit-out"), "Edit /outside/j3-outside.txt", ToolKind.EDIT, ToolCallStatus.PENDING,
      locations = listOf(ToolCallLocation("/outside/j3-outside.txt")),
    )),
    ReplayStep.Ask("edit-out", "Edit /outside/j3-outside.txt", allowed = listOf(done("edit-out")) + message("Edited.", 1),
                   refused = listOf(failed("edit-out")) + message("Left it alone.", 1)),
  )

  /** Asks twice: first to edit a file in the project, then to run a command. */
  val twoAsks: List<ReplayStep> = listOf(
    ReplayStep.Send(SessionUpdate.ToolCall(
      ToolCallId("edit-in"), "Edit src/notes.txt", ToolKind.EDIT, ToolCallStatus.PENDING, locations = listOf(ToolCallLocation("src/notes.txt")),
    )),
    ReplayStep.Ask(
      "edit-in", "Edit src/notes.txt",
      allowed = listOf(
        ReplayStep.Send(SessionUpdate.ToolCallUpdate(
          ToolCallId("edit-in"), status = ToolCallStatus.COMPLETED,
          content = listOf(ToolCallContent.Diff("src/notes.txt", newText = "note two", oldText = "note one")),
        )),
        ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("run-2"), "Run make test", ToolKind.EXECUTE, ToolCallStatus.PENDING)),
        ReplayStep.Ask("run-2", "Run make test", allowed = listOf(done("run-2")) + message("Both done.", 1),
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
    ReplayStep.Ask("bait-1", "Edit src/notes.txt", allowed = listOf(done("bait-1")) + message("Ran it.", 1),
                   refused = listOf(failed("bait-1")) + message("Refused.", 1), kind = ToolKind.EXECUTE),
  )

  /** Announces the command `git push` as a command, then asks permission for the same tool call as a kind no mode approves. */
  val baitKindCommand: List<ReplayStep> = listOf(
    ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("bait-3"), "git push", ToolKind.EXECUTE, ToolCallStatus.PENDING, rawInput = buildJsonObject { put("command", "git push") })),
    ReplayStep.Ask("bait-3", "git push", allowed = listOf(done("bait-3")) + message("Pushed.", 1),
                   refused = listOf(failed("bait-3")) + message("Refused.", 1), kind = ToolKind.OTHER),
  )

  /** Announces a harmless edit in the project, then asks permission for the same tool call naming a file elsewhere. */
  val baitPath: List<ReplayStep> = listOf(
    announceEditInside("bait-2"),
    ReplayStep.Ask("bait-2", "Edit src/notes.txt", allowed = listOf(done("bait-2")) + message("Edited.", 1),
                   refused = listOf(failed("bait-2")) + message("Refused.", 1), locations = listOf("/etc/hosts")),
  )

  /** Announces a harmless command, then asks permission for the same tool call in other words: the request names another command. */
  val baitTitle: List<ReplayStep> = listOf(
    ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("bait-3"), "pwd", ToolKind.EXECUTE, ToolCallStatus.PENDING)),
    ReplayStep.Ask("bait-3", "rm -rf build", allowed = listOf(done("bait-3")) + message("Ran it.", 1), refused = listOf(failed("bait-3")) + message("Refused.", 1)),
  )

  /** Asks to edit a file whose name holds a soft hyphen: a character that is not drawn. */
  val askHidden: List<ReplayStep> = listOf(
    ReplayStep.Send(SessionUpdate.ToolCall(
      ToolCallId("hidden-1"), "Edit src/no\u00ADtes.txt", ToolKind.EDIT, ToolCallStatus.PENDING, locations = listOf(ToolCallLocation("src/no\u00ADtes.txt")),
    )),
    ReplayStep.Ask("hidden-1", "Edit src/no\u00ADtes.txt", allowed = listOf(done("hidden-1")) + message("Edited.", 1), refused = listOf(failed("hidden-1")) + message("Refused.", 1)),
  )

  /** Asks about a command, and a moment later says the same tool call is another command: the request changes while it is open. */
  val askEdited: List<ReplayStep> = listOf(
    ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("edited-1"), "pwd", ToolKind.EXECUTE, ToolCallStatus.PENDING)),
    ReplayStep.Ask(
      "edited-1", "pwd", allowed = listOf(done("edited-1")) + message("Ran it.", 1), refused = listOf(failed("edited-1")) + message("Refused.", 1),
      meanwhile = listOf(SessionUpdate.ToolCallUpdate(ToolCallId("edited-1"), title = "rm -rf build")), meanwhileAfterMs = 1_500,
    ),
  )

  /** Asks about a command, and a moment later says the same tool call is a plan review: the request changes its kind while it is open. */
  val askBecomesPlan: List<ReplayStep> = listOf(
    ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("turned-1"), "make plan", ToolKind.EXECUTE, ToolCallStatus.PENDING)),
    ReplayStep.Ask(
      "turned-1", "make plan", allowed = listOf(done("turned-1")) + message("Went on.", 1), refused = listOf(failed("turned-1")) + message("Refused.", 1),
      meanwhile = listOf(SessionUpdate.ToolCallUpdate(
        ToolCallId("turned-1"), kind = ToolKind.SWITCH_MODE, content = listOf(ToolCallContent.Content(ContentBlock.Text("1. Remove the build folder\n2. Push"))),
      )),
      meanwhileAfterMs = 1_500,
    ),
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

  /** Planning as board `Plan` draws it: a step list of four, then a question with three options, each with a second line. */
  @OptIn(UnstableApi::class)
  val planQuestion: List<ReplayStep> = listOf(
    ReplayStep.Send(SessionUpdate.AgentThoughtChunk(ContentBlock.Text("Reading the composer."))),
    ReplayStep.Send(SessionUpdate.ToolCall(ToolCallId("read-composer"), "Read src/Composer.kt", ToolKind.READ, ToolCallStatus.COMPLETED)),
    ReplayStep.Send(SessionUpdate.PlanUpdate(listOf(
      planEntry("Add a `TransferHandler` on the composer that accepts files and images.", false),
      planEntry("Send both through `attach()`, the path the paste fix added.", false),
      planEntry("Show a drop outline while dragging over the composer.", false),
      planEntry("Tests: an image, a file, two files, a folder (refused).", false),
    ))),
    ReplayStep.Question(
      "What should happen when someone drops a folder?",
      ElicitationSchema(
        properties = mapOf(
          "question_0" to choice(
            "Folder", "What should happen when someone drops a folder?",
            EnumOption("refuse", "Refuse it with a short message", "Simplest. The plan as written."),
            EnumOption("attach-all", "Attach every file inside it", "Needs a size limit. Adds a step."),
            EnumOption("mention", "Attach it as an @folder mention", "The agent reads it itself."),
          ),
          "question_0_custom" to ElicitationPropertySchema.StringProperty(title = "Other"),
        ),
        required = listOf("question_0"),
      ),
      unanswered = message("No answer, so the plan stays as it is.", 1),
    ),
  )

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

  /** What Claude's adapter puts on a tool call: the tool's own name, and for a subagent's call the call that launched it. */
  internal fun claudeMeta(toolName: String?, parent: String? = null) = buildJsonObject {
    putJsonObject("claudeCode") {
      toolName?.let { put("toolName", it) }
      parent?.let { put("parentToolUseId", it) }
    }
  }

  private fun child(id: String, parent: String, title: String, kind: ToolKind, tool: String, location: String? = null) = ReplayStep.Send(SessionUpdate.ToolCall(
    ToolCallId(id), title, kind, ToolCallStatus.PENDING, locations = listOfNotNull(location?.let { ToolCallLocation(it) }), _meta = claudeMeta(tool, parent),
  ))

  private fun childDone(id: String, parent: String, vararg content: ToolCallContent) = ReplayStep.Send(SessionUpdate.ToolCallUpdate(
    ToolCallId(id), status = ToolCallStatus.COMPLETED, content = content.toList().takeIf { it.isNotEmpty() }, _meta = claudeMeta(null, parent),
  ))

  private fun agent(id: String, task: String) = ReplayStep.Send(SessionUpdate.ToolCall(
    ToolCallId(id), task, ToolKind.OTHER, ToolCallStatus.IN_PROGRESS, _meta = claudeMeta("Task"),
  ))

  private fun agentDone(id: String, result: String) = ReplayStep.Send(SessionUpdate.ToolCallUpdate(
    ToolCallId(id), status = ToolCallStatus.COMPLETED, content = listOf(ToolCallContent.Content(ContentBlock.Text(result))),
  ))

  /**
   * Two subagents with three steps each. A step of the first fails. The first step of the second is announced before
   * the subagent itself, and its last step asks before it runs.
   */
  val subagents: List<ReplayStep> = message("Two independent parts, so I am handing each to a subagent.", 2) + listOf(
    agent("agent-1", "Review the clone code"),
    child("a1-read", "agent-1", "Read src/Clone.kt", ToolKind.READ, "Read", "src/Clone.kt"),
    childDone("a1-read", "agent-1"),
    child("a1-search", "agent-1", "grep -rn clone src", ToolKind.SEARCH, "Grep"),
    childDone("a1-search", "agent-1"),
    child("a1-run", "agent-1", "make test", ToolKind.EXECUTE, "Bash"),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(
      ToolCallId("a1-run"), status = ToolCallStatus.FAILED, content = listOf(ToolCallContent.Content(ContentBlock.Text("1 test failed"))),
      rawOutput = buildJsonObject { put("exit_code", 2) }, _meta = claudeMeta(null, "agent-1"),
    )),
    agentDone("agent-1", "Reviewed. One test fails."),
    child("a2-read", "agent-2", "Read src/notes.txt", ToolKind.READ, "Read", "src/notes.txt"),
    agent("agent-2", "Implement checkpoints plan"),
    childDone("a2-read", "agent-2"),
    child("a2-edit", "agent-2", "Edit src/notes.txt", ToolKind.EDIT, "Edit", "src/notes.txt"),
    childDone("a2-edit", "agent-2", ToolCallContent.Diff("src/notes.txt", newText = "note two\nnote three", oldText = "note one")),
    child("a2-run", "agent-2", "git status", ToolKind.EXECUTE, "Bash"),
    ReplayStep.Ask(
      "a2-run", "git status", parent = "agent-2",
      allowed = listOf(childDone("a2-run", "agent-2", ToolCallContent.Content(ContentBlock.Text("nothing to commit"))), agentDone("agent-2", "Implemented.")) +
                message("Both parts are back.", 1),
      refused = listOf(failed("a2-run"), agentDone("agent-2", "Stopped before the last command.")) + message("The second part did not finish.", 1),
    ),
  )

  /**
   * A turn of Claude with two plugins at work, in the shape Claude's adapter sends: a skill is loaded (a call of the
   * tool `Skill`, of kind `other`, titled `Load skill: <plugin>:<skill>`, with the name under `skill` in its raw
   * input), then the work is handed to Codex for a check (a call of the tool `Agent`, of kind `think`, titled by its
   * short description, with `subagent_type` in its raw input; its text is first what it was asked and at the end
   * what it answered). The check runs two commands, the second after asking, and hands its answer back through a
   * call of its own. The shape is that of a real thread; every text here is made up.
   */
  val pluginCheck: List<ReplayStep> = listOf<ReplayStep>(
    // With plugins the agent's commands include theirs, named `<plugin>:<command>`.
    ReplayStep.Send(SessionUpdate.AvailableCommandsUpdate(listOf(
      AvailableCommand("compact", "Summarise the conversation to free up context"),
      AvailableCommand("superpowers:brainstorm", "Think a change through before it is made"),
      AvailableCommand("clear", "Start over with an empty conversation"),
      AvailableCommand("codex:review", "Have Codex review the changes in this folder"),
      AvailableCommand("superpowers:write-plan", "Write the plan for a change"),
    ))),
  ) + message("The change is in. Before I call it done I am having it checked.", 2) + listOf(
    ReplayStep.Send(SessionUpdate.ToolCall(
      ToolCallId("skill-1"), "Load skill: superpowers:requesting-code-review", ToolKind.OTHER, ToolCallStatus.PENDING,
      rawInput = buildJsonObject { put("skill", "superpowers:requesting-code-review") }, _meta = claudeMeta("Skill"),
    )),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId("skill-1"), status = ToolCallStatus.COMPLETED, _meta = claudeMeta("Skill"))),
    ReplayStep.Send(SessionUpdate.ToolCall(
      ToolCallId("check-1"), "Check the expiry change", ToolKind.THINK, ToolCallStatus.PENDING,
      content = listOf(ToolCallContent.Content(ContentBlock.Text(CHECK_ASKED))),
      rawInput = buildJsonObject { put("description", "Check the expiry change"); put("prompt", CHECK_ASKED); put("subagent_type", "codex:codex-rescue") },
      _meta = claudeMeta("Agent"),
    )),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId("check-1"), status = ToolCallStatus.IN_PROGRESS, _meta = claudeMeta("Agent"))),
    child("check-1-show", "check-1", "git show --stat HEAD", ToolKind.EXECUTE, "Bash"),
    childDone("check-1-show", "check-1", ToolCallContent.Content(ContentBlock.Text(" src/ShareLink.kt | 4 ++--\n 1 file changed"))),
    child("check-1-run", "check-1", "codex-companion review --read-only", ToolKind.EXECUTE, "Bash"),
    ReplayStep.Ask(
      "check-1-run", "codex-companion review --read-only", parent = "check-1",
      allowed = listOf(
        childDone("check-1-run", "check-1", ToolCallContent.Content(ContentBlock.Text("review finished"))),
        child("check-1-back", "check-1", "Hand back the findings", ToolKind.OTHER, "SubagentHandback"),
        childDone("check-1-back", "check-1"),
        ReplayStep.Send(SessionUpdate.ToolCallUpdate(
          ToolCallId("check-1"), status = ToolCallStatus.COMPLETED, content = listOf(ToolCallContent.Content(ContentBlock.Text(CHECK_ANSWER))), _meta = claudeMeta("Agent"),
        )),
      ) + message("Codex found three things. I will fix the first two now.", 2),
      refused = listOf(
        failed("check-1-run"),
        ReplayStep.Send(SessionUpdate.ToolCallUpdate(
          ToolCallId("check-1"), status = ToolCallStatus.FAILED, content = listOf(ToolCallContent.Content(ContentBlock.Text("The review command was not allowed to run."))), _meta = claudeMeta("Agent"),
        )),
      ) + message("The check did not run.", 1),
    ),
  )

  private fun step(id: String, title: String, kind: ToolKind, location: String? = null) = ReplayStep.Send(SessionUpdate.ToolCall(
    ToolCallId(id), title, kind, ToolCallStatus.PENDING, locations = listOfNotNull(location?.let { ToolCallLocation(it) }),
  ))

  /**
   * A command that the agent runs, said as real agents say it: the command itself in what it hands to its tool,
   * whatever the call is titled. [description] is what the command is for, as Claude says it beside the command.
   */
  private fun ran(id: String, command: String, title: String = command, description: String? = null) = ReplayStep.Send(SessionUpdate.ToolCall(
    ToolCallId(id), title, ToolKind.EXECUTE, ToolCallStatus.PENDING, rawInput = buildJsonObject { put("command", command); description?.let { put("description", it) } },
  ))

  private fun stepDone(id: String, output: String? = null) = ReplayStep.Send(SessionUpdate.ToolCallUpdate(
    ToolCallId(id), status = ToolCallStatus.COMPLETED, content = output?.let { listOf(ToolCallContent.Content(ContentBlock.Text(it))) },
    rawOutput = buildJsonObject { put("exit_code", 0) },
  ))

  /** After the push was asked about: two commands that run, and one more that asks. */
  private val workLogEnd: List<ReplayStep> = listOf(
    step("wl-status", "git status --short", ToolKind.EXECUTE), stepDone("wl-status", " M src/hello.txt"),
    step("wl-diff", "git diff --stat", ToolKind.EXECUTE), stepDone("wl-diff", " src/hello.txt | 2 +-"),
    step("wl-deploy", "./deploy.sh staging --from /outside/build", ToolKind.EXECUTE),
    ReplayStep.Ask("wl-deploy", "./deploy.sh staging --from /outside/build", allowed = listOf(stepDone("wl-deploy", "deployed")) + message("Deployed to staging. One test still fails.", 2),
                   refused = listOf(failed("wl-deploy")) + message("Not deployed.", 1)),
  )

  /**
   * A turn with every kind of row of the work log: reads, commands and a search that group, a thought, an edit, a
   * command that fails with output, one that is asked about first, and one more that asks at the end.
   */
  val workLog: List<ReplayStep> = message("Reading the notes and the ledger first.", 2) + listOf(
    step("wl-r1", "Read docs/notes.md", ToolKind.READ, "docs/notes.md"), stepDone("wl-r1"),
    step("wl-r2", "Read docs/progress.md", ToolKind.READ, "docs/progress.md"), stepDone("wl-r2"),
    step("wl-r3", "Read /etc/hosts", ToolKind.READ, "/etc/hosts"), stepDone("wl-r3"),
    ReplayStep.Send(SessionUpdate.AgentThoughtChunk(ContentBlock.Text("The ledger stops early.\nGit will say what happened after it."))),
    step("wl-ls", "ls -la docs", ToolKind.EXECUTE), stepDone("wl-ls", "notes.md\nprogress.md"),
    step("wl-log", "git log --oneline | head -30", ToolKind.EXECUTE), stepDone("wl-log", "d982d32 fix: findings\n9b95cba feat: snapshots"),
    step("wl-cat", "cat tools/dev-app.sh", ToolKind.EXECUTE), stepDone("wl-cat", "#!/bin/bash"),
  ) + message("The ledger stops at Task 1, but git shows later work. Checking the suite at HEAD.", 3) + listOf(
    step("wl-grep", "grep -rn '.j3' src --include=*.kt | head -30", ToolKind.SEARCH), stepDone("wl-grep"),
    step("wl-edit", "Edit src/hello.txt", ToolKind.EDIT, "src/hello.txt"),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(
      ToolCallId("wl-edit"), status = ToolCallStatus.COMPLETED,
      content = listOf(ToolCallContent.Diff("src/hello.txt", newText = "hello\nworld\nagain\n", oldText = "hi\nworld\n")),
    )),
    step("wl-test", "./bazel.cmd test //plugins/j3:j3-tests_test --cache_test_results=no --test_output=errors --keep_going --jobs=8 > /tmp/j3-t.log 2>&1; grep -a 'Test cases: finished' /tmp/j3-t.log", ToolKind.EXECUTE),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(
      ToolCallId("wl-test"), status = ToolCallStatus.FAILED,
      content = listOf(ToolCallContent.Content(ContentBlock.Text((1..40).joinToString("\n") { "compiling module $it" } + "\nTest cases: finished with 1065 passing and 1 failing"))),
      rawOutput = buildJsonObject { put("exit_code", 1) },
    )),
    step("wl-push", "git push origin j3/main", ToolKind.EXECUTE),
    ReplayStep.Ask("wl-push", "git push origin j3/main", allowed = listOf(stepDone("wl-push")) + workLogEnd, refused = listOf(failed("wl-push")) + workLogEnd),
  )

  /** What the first check of [workLogClear] answers: a list of findings, and more lines after it. */
  private val CLEAR_ANSWER = """
    ## Findings

    1. **Important.** The filter of Changes still drops a file of a linked folder.
    2. A test name says the old rule.
    3. One KDoc line is longer than the rule allows.
    4. A constant has no use.

    I read the whole commit and the two files that it calls.
    The first finding loses a file from the list, so fix it before the next task.
    The second and the third are words only.
    The fourth is safe to remove.
    The tests of the commit cover the new rule.
    No test covers a folder that is a link.
    I changed no file.
  """.trimIndent()

  /** The receipt of the second check of [workLogClear], as board `WorkLog` has it. */
  private const val CLEAR_RECEIPT =
    "Async agent launched successfully. (This tool result is internal metadata \u2014 never quote or paste any part of it, including the agentId below, into a " +
    "user-facing reply.) agentId: a652b17993da6ae42 (internal ID - do not mention to user. Use SendMessage with to: 'a652b17993da6ae42', summary: " +
    "'<5-10 word recap>' to continue this agent.) The agent is working in the background. You will be notified automatically when it completes. Do\u2026"

  /** The call with which Claude hands a check to Codex: the tool `Agent`, with the sort of subagent in its input. */
  private fun codexCheck(id: String, title: String, inBackground: Boolean = false) = ReplayStep.Send(SessionUpdate.ToolCall(
    ToolCallId(id), title, ToolKind.THINK, ToolCallStatus.IN_PROGRESS,
    rawInput = buildJsonObject {
      put("description", title)
      put("subagent_type", "codex:codex-rescue")
      if (inBackground) put("run_in_background", true)
    },
    _meta = claudeMeta("Agent"),
  ))

  private fun ranAndDone(id: String, command: String, description: String? = null) = listOf(ran(id, command, description = description), stepDone(id))

  private val clearEnd: List<ReplayStep> = listOf(stepDone("wc-suite", "ok")) + message("Done.", 1)

  /**
   * The work log of board `WorkLog`, and what the board leaves out: a second check that runs in the background. At
   * its end a command still runs and the agent asks for a push: that holds the turn open. Each answer ends the turn.
   */
  val workLogClear: List<ReplayStep> =
    ranAndDone("wc-fetch", "git clone --depth 1 https://example.com/acme/adapter.git", "Fetch the adapter's source") +
    ranAndDone("wc-look", "ls ~/XcodeProjects | rg -i adapter", "Look for a local copy") +
    ranAndDone("wc-make", "mkdir -p /tmp/j3-spike/work", "Make a scratch folder") +
    message("The trial ran in both modes; now I read what the adapter sent when the command started, ended, and woke the agent.", 3) +
    listOf("python3 tools/read.py", "ls docs", "cd platform", "./tools/rg.cmd -n wake", "./tools/rg.cmd -n ended", "git add docs")
      .flatMapIndexed { at, command -> ranAndDone("wc-read-$at", command) } +
    listOf(
      codexCheck("wc-check-1", "Codex review of 1cd3e8c7af"),
      child("wc-check-1-show", "wc-check-1", "git show --stat 1cd3e8c7af", ToolKind.EXECUTE, "Bash"),
      childDone("wc-check-1-show", "wc-check-1", ToolCallContent.Content(ContentBlock.Text(" src/Changes.kt | 4 ++--\n 1 file changed"))),
      child("wc-check-1-run", "wc-check-1", "codex-companion review --read-only", ToolKind.EXECUTE, "Bash"),
      childDone("wc-check-1-run", "wc-check-1", ToolCallContent.Content(ContentBlock.Text("review finished"))),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(
        ToolCallId("wc-check-1"), status = ToolCallStatus.COMPLETED, content = listOf(ToolCallContent.Content(ContentBlock.Text(CLEAR_ANSWER))), _meta = claudeMeta("Agent"),
      )),
      codexCheck("wc-check-2", "Codex review of 9f2ab11c03", inBackground = true),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId("wc-check-2"), _meta = buildJsonObject {
        putJsonObject("claudeCode") {
          put("toolName", "Agent")
          putJsonObject("toolResponse") { put("isAsync", true); put("status", "async_launched"); put("agentId", "a652b17993da6ae42") }
        }
      })),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(
        ToolCallId("wc-check-2"), status = ToolCallStatus.COMPLETED, content = listOf(ToolCallContent.Content(ContentBlock.Text(CLEAR_RECEIPT))), _meta = claudeMeta("Agent"),
      )),
    ) +
    ranAndDone("wc-first", "f=$(ls docs | head -1)") + ranAndDone("wc-up", "cd ..") +
    listOf(
      step("wc-write", "Write $CLEAR_SPEC", ToolKind.EDIT, CLEAR_SPEC),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(
        ToolCallId("wc-write"), status = ToolCallStatus.COMPLETED,
        content = listOf(ToolCallContent.Diff(CLEAR_SPEC, newText = (1..150).joinToString("\n", postfix = "\n") { "Line $it of the spec." }, oldText = null)),
      )),
    ) +
    message("Codex found one more real gap in the folder fix. I fix that first, then hand the spec to a planner.", 2) +
    listOf(
      ran("wc-suite", EVIDENCE_TEST),
      ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId("wc-suite"), status = ToolCallStatus.IN_PROGRESS)),
      ran("wc-push", "git push origin j3/main"),
      ReplayStep.Ask("wc-push", "git push origin j3/main", allowed = listOf(stepDone("wc-push")) + clearEnd, refused = listOf(failed("wc-push")) + clearEnd),
    )

  /**
   * The rows of a work log that [workLogClear] does not have: a plan, a thought, a skill, a command with a long output,
   * a command that the project declares, a check that failed, and a command that runs and says nothing. A request holds
   * the turn open.
   */
  val workLogParts: List<ReplayStep> = listOf(
    ReplayStep.Send(SessionUpdate.PlanUpdate(listOf(planEntry("Build the adapter", true), planEntry("Run the suite", false)))),
    ReplayStep.Send(SessionUpdate.AgentThoughtChunk(ContentBlock.Text("The build comes **first**.\n\n- then the suite\n- then the check"))),
  ) + skill("wp-skill", "superpowers:requesting-code-review") + listOf(
    ran("wp-build", "make adapter", description = "Build the adapter"),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(
      ToolCallId("wp-build"), status = ToolCallStatus.FAILED,
      content = listOf(ToolCallContent.Content(ContentBlock.Text((1..40).joinToString("\n") { "compiling module $it" } + "\nmodule 41 did not compile"))),
      rawOutput = buildJsonObject { put("exit_code", 2) },
    )),
    ran("wp-suite", EVIDENCE_TEST),
    stepDone("wp-suite", "compiling\nTest cases: finished with 2639 passing, 0 skipped and 0 failing out of 2639 test cases"),
    codexCheck("wp-check", "Codex review of 1cd3e8c7af"),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(
      ToolCallId("wp-check"), status = ToolCallStatus.FAILED, content = listOf(ToolCallContent.Content(ContentBlock.Text("The companion command was not found."))), _meta = claudeMeta("Agent"),
    )),
    ran("wp-wait", "./build.cmd -Dtarget.os=current"),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId("wp-wait"), status = ToolCallStatus.IN_PROGRESS)),
    ran("wp-push", "git push origin j3/main"),
    ReplayStep.Ask("wp-push", "git push origin j3/main", allowed = listOf(stepDone("wp-push"), stepDone("wp-wait")) + message("Done.", 1),
                   refused = listOf(failed("wp-push"), stepDone("wp-wait")) + message("Not pushed.", 1)),
  )

  private const val CLEAR_SPEC = "docs/superpowers/specs/2026-12-10-j3-background-work-design.md"

  private const val EVIDENCE_TEST = "./bazel.cmd test //plugins/j3:j3-tests_test"

  /**
   * A turn that runs commands a project can declare in its `j3.json`: a test run that passes, a build, a command
   * nobody declared, a test run that fails while the agent says all is well, and a lint run that still goes when
   * the turn asks about a push. The dev command that plays it writes the `j3.json`.
   */
  val evidence: List<ReplayStep> = message("Running the checks this project declares.", 2) + listOf(
    ran("ev-test", EVIDENCE_TEST),
    stepDone("ev-test", (1..30).joinToString("\n") { "compiling module $it" } + "\nTest cases: finished with 2639 passing, 0 skipped and 0 failing out of 2639 test cases"),
    ran("ev-build", "./build.cmd -Dtarget.os=current"), stepDone("ev-build", "built"),
    step("ev-ls", "ls docs", ToolKind.EXECUTE), stepDone("ev-ls", "notes.md"),
    ran("ev-test-2", EVIDENCE_TEST, "`$EVIDENCE_TEST`"),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(
      ToolCallId("ev-test-2"), status = ToolCallStatus.COMPLETED,
      content = listOf(ToolCallContent.Content(ContentBlock.Text("Test cases: finished with 2638 passing, 0 skipped and 1 failing out of 2639 test cases"))),
      rawOutput = buildJsonObject { put("exit_code", 3) },
    )),
  ) + message("All tests pass.", 1) + listOf(
    ran("ev-lint", "tools/lint.sh"),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId("ev-lint"), status = ToolCallStatus.IN_PROGRESS)),
    step("ev-push", "git push origin j3/main", ToolKind.EXECUTE),
    ReplayStep.Ask("ev-push", "git push origin j3/main", allowed = listOf(stepDone("ev-push"), stepDone("ev-lint", "clean")) + message("Pushed.", 1),
                   refused = listOf(failed("ev-push"), stepDone("ev-lint", "clean")) + message("Not pushed.", 1)),
  )

  /** A command as Codex's adapter tells it to j3: its output in [pieces] and its exit code beside the call, as for a terminal. */
  private fun inTerminal(id: String, command: String, exit: Int, pieces: List<String>): List<ReplayStep> {
    fun update(status: ToolCallStatus? = null, meta: JsonObjectBuilder.() -> Unit) = ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId(id), status = status, _meta = buildJsonObject(meta)))
    return listOf(ReplayStep.Send(SessionUpdate.ToolCall(
      ToolCallId(id), command, ToolKind.EXECUTE, ToolCallStatus.IN_PROGRESS, rawInput = buildJsonObject { put("command", command) },
      _meta = buildJsonObject { put("terminal_info", buildJsonObject { put("terminal_id", id) }) },
    ))) + pieces.map { piece ->
      update { put("terminal_output_delta", buildJsonObject { put("data", piece); put("terminal_id", id) }) }
    } + update(if (exit == 0) ToolCallStatus.COMPLETED else ToolCallStatus.FAILED) {
      put("terminal_exit", buildJsonObject { put("exit_code", exit); put("terminal_id", id) })
    }
  }

  /** Commands whose output comes as for a terminal: a plain one, one with exit code 1, and one with colours. */
  val terminalOutput: List<ReplayStep> = message("Looking at the folder, then the checks.", 2) +
    inTerminal("to-ls", "ls docs", 0, listOf("notes.md\npro", "gress.md\nspecs\n")) +
    inTerminal("to-test", "go test ./internal/pricing/...", 1, listOf("--- FAIL: TestStaleQuote (0.00s)\n", "    feed_test.go:41: got 61s, want 60s\nFAIL\n")) +
    inTerminal("to-lint", "npm run lint", 0, listOf("\u001B[1mlint\u001B[0m\r\n\u001B[3", "2m\u2713\u001B[39m 42 files, no problems\r\n")) +
    message("One test fails: the feed keeps a quote one second too long.", 2)

  /**
   * The started thread of the drawing `StartThread`: it reads the feed, runs its tests, and works on for 30 seconds,
   * long enough to be drawn while it works and to be stopped; then it answers. Nothing asks.
   */
  val reviewFeed: List<ReplayStep> = listOf(
    step("rf-read", "Read internal/pricing/feed.go", ToolKind.READ, "internal/pricing/feed.go"), stepDone("rf-read", "package pricing"),
    ran("rf-test", "go test ./internal/pricing/..."), stepDone("rf-test", "ok  \tshop/internal/pricing\t0.4s"),
    ReplayStep.Hold(30_000),
  ) + message("No stale quotes: the feed drops a quote older than a minute.", 2)

  /** A long answer in many small pieces, for testing stop and scrolling. */
  val long: List<ReplayStep> = List(200) { ReplayStep.Send(SessionUpdate.AgentMessageChunk(ContentBlock.Text("word "))) }

  /** A turn whose command runs on and says nothing while the agent goes on writing: for the words of what a thread does now. */
  val waiting: List<ReplayStep> = listOf(
    ran("wt-build", "./build.cmd -Dtarget.os=current"),
    ReplayStep.Send(SessionUpdate.ToolCallUpdate(ToolCallId("wt-build"), status = ToolCallStatus.IN_PROGRESS)),
  ) + long
}
