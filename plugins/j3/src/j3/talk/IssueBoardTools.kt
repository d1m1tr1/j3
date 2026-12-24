package j3.talk

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal const val BOARDS_MAX = 30
internal const val GH_BOARD_SCOPE_COMMAND = "gh auth refresh -s project"
private val BOARD_JSON = Json { ignoreUnknownKeys = true }

/** Saved GitHub board choice for a project (`settings.json` per project). */
@Serializable
data class ProjectBoardChoice(
  val boardId: String? = null,
  val title: String? = null,
  /** True when the user explicitly chose "No board for this project". */
  val none: Boolean = false,
)

/** One GitHub Projects v2 board offered in F6 or `Settings › Git`. */
@Serializable
data class GitHubBoardOption(
  val id: String,
  val title: String,
  val owner: String,
  val cardCount: Int,
  val linkedToRepo: Boolean,
  val columns: List<String>,
  val hasStatusField: Boolean = columns.isNotEmpty(),
)

/** Order linked boards first, then writable boards, up to [BOARDS_MAX]. */
internal fun orderBoards(boards: List<GitHubBoardOption>): List<GitHubBoardOption> =
  boards.sortedWith(compareByDescending<GitHubBoardOption> { it.linkedToRepo }.thenBy { it.title.lowercase() }).take(BOARDS_MAX)

/**
 * Two-step add + move execution for a board card (#92 Step 6c).
 * Persists step 1 before running step 2 so partial completion is reported accurately.
 */
internal fun executeBoardMoveTwoStep(
  record: IssueChangeRecord,
  existingItemId: String?,
  targetColumn: String,
  persist: (IssueChangeRecord) -> Unit,
  addCard: () -> Pair<String?, GhFailure>,
  moveCard: (cardItemId: String) -> GhFailure,
  stillAllowed: () -> String? = { null },
): IssueChangeRecord {
  if (record.status != IssueChangeStatus.PENDING_CARD) return record
  stillAllowed()?.let { refusal ->
    val failed = record.copy(
      status = IssueChangeStatus.FAILED_NOT_SENT,
      resultLine = "Not moved. $refusal",
      canTryAgain = false,
      bodyShown = record.bodyShown?.take(200),
    )
    persist(failed)
    return failed
  }
  val itemId = if (!existingItemId.isNullOrBlank()) {
    existingItemId
  }
  else {
    // Persist SENDING before addCard() so a crash never leaves an untracked add.
    persist(record.copy(status = IssueChangeStatus.SENDING))
    val (addedId, addFail) = addCard()
    if (addedId.isNullOrBlank() || addFail != GhFailure.NONE) {
      val unclear = addFail == GhFailure.TIMED_OUT || addFail == GhFailure.OVERSIZED || addFail == GhFailure.OTHER || addFail == GhFailure.NONE
      val failed = record.copy(
        status = if (unclear) IssueChangeStatus.NOT_KNOWN else IssueChangeStatus.FAILED_NOT_SENT,
        resultLine = if (unclear) "GitHub did not answer clearly. #${record.number} may be on the board: look first." else "Not moved. Could not add #${record.number} to the board.",
        canTryAgain = !unclear && mayOfferTryAgain(addFail),
      )
      persist(failed)
      return failed
    }
    addedId
  }
  val afterStep1 = record.copy(stepOneDone = true, status = IssueChangeStatus.SENDING)
  persist(afterStep1)

  stillAllowed()?.let { refusal ->
    val partial = afterStep1.copy(
      status = IssueChangeStatus.FAILED_NOT_SENT,
      resultLine = "#${record.number} is on the board now, but not in $targetColumn. $refusal",
      canTryAgain = false,
      bodyShown = record.bodyShown?.take(200),
    )
    persist(partial)
    return partial
  }

  val moveFail = moveCard(itemId)
  if (moveFail != GhFailure.NONE) {
    val unclear = moveFail == GhFailure.TIMED_OUT || moveFail == GhFailure.OVERSIZED || moveFail == GhFailure.OTHER
    val partial = afterStep1.copy(
      status = if (unclear) IssueChangeStatus.NOT_KNOWN else IssueChangeStatus.FAILED_NOT_SENT,
      resultLine = if (unclear) {
        "#${record.number} is on the board now, but could not verify whether it moved to $targetColumn. Check the board first."
      }
      else {
        "#${record.number} is on the board now, but not in $targetColumn."
      },
      canTryAgain = false,
    )
    persist(partial)
    return partial
  }
  val done = afterStep1.copy(
    status = IssueChangeStatus.SUCCEEDED,
    toColumn = targetColumn,
    resultLine = "Moved #${record.number} to $targetColumn",
    canTryAgain = false,
  )
  persist(done)
  return done
}

/**
 * When a project's board changes, clear "Don't ask again" grants for ALL threads in that project.
 */
internal fun revokeGrantsForProjectChange(
  projectPath: String,
  threads: List<j3.threads.J3Thread>,
  grants: Map<String, IssueAutoGrant>,
): Map<String, IssueAutoGrant> {
  val affectedIds = threads.filter { it.projectPath == projectPath }.mapTo(HashSet()) { it.id }
  return grants.filterKeys { it !in affectedIds }
}

private fun splitOwnerRepo(repo: String): Pair<String, String>? {
  val parts = repo.split("/")
  if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) return null
  return parts[0] to parts[1]
}

/**
 * Read-only GraphQL query listing GitHub Projects v2 boards linked to [repo].
 * Never mutates GitHub state.
 */
internal fun fetchGitHubBoards(
  repo: String,
  runner: (args: List<String>, stdin: String?) -> Pair<GhCommandOutput?, GhFailure>,
): Pair<List<GitHubBoardOption>, GhFailure> {
  val (owner, name) = splitOwnerRepo(repo) ?: return emptyList<GitHubBoardOption>() to GhFailure.OTHER
  val query = """
    query(${"$"}owner: String!, ${"$"}name: String!) {
      repository(owner: ${"$"}owner, name: ${"$"}name) {
        projectsV2(first: $BOARDS_MAX) {
          nodes {
            id
            title
            owner { ... on Organization { login } ... on User { login } }
            items { totalCount }
            fields(first: 20) {
              nodes {
                ... on ProjectV2SingleSelectField {
                  name
                  options { name }
                }
              }
            }
          }
        }
      }
    }
  """.trimIndent()
  val payload = buildJsonObject {
    put("query", query)
    put("variables", buildJsonObject {
      put("owner", owner)
      put("name", name)
    })
  }.toString()
  val (res, fail) = runner(listOf("api", "--hostname", "github.com", "graphql", "--input", "-"), payload)
  if (res == null || fail != GhFailure.NONE) return emptyList<GitHubBoardOption>() to fail
  val root = try { BOARD_JSON.parseToJsonElement(res.stdout).jsonObject } catch (_: Exception) {
    return emptyList<GitHubBoardOption>() to GhFailure.OTHER
  }
  if ("errors" in root) {
    return emptyList<GitHubBoardOption>() to classifyGhFailure(root["errors"].toString())
  }
  val nodes = (root["data"] as? JsonObject)
    ?.get("repository")?.let { it as? JsonObject }
    ?.get("projectsV2")?.let { it as? JsonObject }
    ?.get("nodes") as? JsonArray
    ?: return emptyList<GitHubBoardOption>() to GhFailure.OTHER
  val boards = nodes.mapNotNull { el ->
    val node = el as? JsonObject ?: return@mapNotNull null
    val id = node["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
    val title = node["title"]?.jsonPrimitive?.content ?: return@mapNotNull null
    val boardOwner = (node["owner"] as? JsonObject)?.get("login")?.jsonPrimitive?.content ?: owner
    val cardCount = (node["items"] as? JsonObject)?.get("totalCount")?.jsonPrimitive?.intOrNull ?: 0
    val statusField = ((node["fields"] as? JsonObject)?.get("nodes") as? JsonArray)
      ?.mapNotNull { it as? JsonObject }
      ?.firstOrNull { (it["name"] as? JsonPrimitive)?.content.equals("Status", ignoreCase = true) }
    val cols = (statusField?.get("options") as? JsonArray)
      ?.mapNotNull { (it as? JsonObject)?.get("name")?.jsonPrimitive?.content }
      ?: emptyList()
    GitHubBoardOption(
      id = id,
      title = title,
      owner = boardOwner,
      cardCount = cardCount,
      linkedToRepo = true,
      columns = cols,
      hasStatusField = cols.isNotEmpty(),
    )
  }
  return orderBoards(boards) to GhFailure.NONE
}

/**
 * Read-only GraphQL query loading the configured board's Status field/columns and issue #[number]'s card position.
 * Returns an empty [IssueBoardMeta] when no board is configured.
 */
internal fun fetchIssueBoardMeta(
  repo: String,
  number: Int,
  choice: ProjectBoardChoice?,
  runner: (args: List<String>, stdin: String?) -> Pair<GhCommandOutput?, GhFailure>,
): Pair<IssueBoardMeta?, GhFailure> {
  if (choice == null || choice.none || choice.boardId.isNullOrBlank()) {
    return IssueBoardMeta() to GhFailure.NONE
  }
  val boardId = choice.boardId
  val (owner, name) = splitOwnerRepo(repo) ?: return null to GhFailure.OTHER
  val query = """
    query(${"$"}owner: String!, ${"$"}name: String!, ${"$"}number: Int!, ${"$"}boardId: ID!) {
      repository(owner: ${"$"}owner, name: ${"$"}name) {
        issue(number: ${"$"}number) {
          id
          projectItems(first: 20) {
            nodes {
              id
              project { id }
              fieldValueByName(name: "Status") {
                ... on ProjectV2ItemFieldSingleSelectValue { name }
              }
            }
          }
        }
      }
      node(id: ${"$"}boardId) {
        ... on ProjectV2 {
          fields(first: 20) {
            nodes {
              ... on ProjectV2SingleSelectField {
                id
                name
                options { id name }
              }
            }
          }
        }
      }
    }
  """.trimIndent()
  val payload = buildJsonObject {
    put("query", query)
    put("variables", buildJsonObject {
      put("owner", owner)
      put("name", name)
      put("number", number)
      put("boardId", boardId)
    })
  }.toString()
  val (res, fail) = runner(listOf("api", "--hostname", "github.com", "graphql", "--input", "-"), payload)
  if (res == null || fail != GhFailure.NONE) return null to fail
  val root = try { BOARD_JSON.parseToJsonElement(res.stdout).jsonObject } catch (_: Exception) {
    return null to GhFailure.OTHER
  }
  if ("errors" in root) {
    return null to classifyGhFailure(root["errors"].toString())
  }
  val data = root["data"] as? JsonObject ?: return null to GhFailure.OTHER
  val repoNode = data["repository"] as? JsonObject ?: return null to GhFailure.OTHER
  val issue = repoNode["issue"] as? JsonObject ?: return null to GhFailure.NOT_FOUND
  val issueNodeId = issue["id"]?.jsonPrimitive?.content
  val projectItems = (issue["projectItems"] as? JsonObject)?.get("nodes") as? JsonArray ?: return null to GhFailure.OTHER
  val itemNode = projectItems
    .mapNotNull { it as? JsonObject }
    .firstOrNull { (it["project"] as? JsonObject)?.get("id")?.jsonPrimitive?.content == boardId }
  val cardId = itemNode?.get("id")?.jsonPrimitive?.content
  val column = (itemNode?.get("fieldValueByName") as? JsonObject)?.get("name")?.jsonPrimitive?.content

  val statusField = ((data["node"] as? JsonObject)?.get("fields") as? JsonObject)
    ?.get("nodes")?.let { it as? JsonArray }
    ?.mapNotNull { it as? JsonObject }
    ?.firstOrNull { (it["name"] as? JsonPrimitive)?.content.equals("Status", ignoreCase = true) }
  val fieldId = statusField?.get("id")?.jsonPrimitive?.content
  val optionNodes = (statusField?.get("options") as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
  val allColumns = optionNodes.mapNotNull { it["name"]?.jsonPrimitive?.content }
  val optionIds = LinkedHashMap<String, String>()
  for (opt in optionNodes) {
    val optName = opt["name"]?.jsonPrimitive?.content ?: continue
    val optId = opt["id"]?.jsonPrimitive?.content ?: continue
    optionIds[optName] = optId
  }
  return IssueBoardMeta(
    boardId = boardId,
    cardId = cardId,
    fieldId = fieldId,
    column = column,
    allColumns = allColumns,
    columnOptionIds = optionIds,
    issueNodeId = issueNodeId,
  ) to GhFailure.NONE
}

internal fun buildBoardAddCardCommand(boardId: String, issueNodeId: String): Pair<List<String>, String> {
  val mutation = """
    mutation(${"$"}projectId: ID!, ${"$"}contentId: ID!) {
      addProjectV2ItemById(input: {projectId: ${"$"}projectId, contentId: ${"$"}contentId}) {
        item { id }
      }
    }
  """.trimIndent()
  val payload = buildJsonObject {
    put("query", mutation)
    put("variables", buildJsonObject {
      put("projectId", boardId)
      put("contentId", issueNodeId)
    })
  }.toString()
  return listOf("api", "--hostname", "github.com", "graphql", "--input", "-") to payload
}

internal fun buildBoardMoveCardCommand(boardId: String, itemId: String, fieldId: String, optionId: String): Pair<List<String>, String> {
  val mutation = """
    mutation(${"$"}projectId: ID!, ${"$"}itemId: ID!, ${"$"}fieldId: ID!, ${"$"}optionId: String!) {
      updateProjectV2ItemFieldValue(input: {projectId: ${"$"}projectId, itemId: ${"$"}itemId, fieldId: ${"$"}fieldId, value: {singleSelectOptionId: ${"$"}optionId}}) {
        projectV2Item { id }
      }
    }
  """.trimIndent()
  val payload = buildJsonObject {
    put("query", mutation)
    put("variables", buildJsonObject {
      put("projectId", boardId)
      put("itemId", itemId)
      put("fieldId", fieldId)
      put("optionId", optionId)
    })
  }.toString()
  return listOf("api", "--hostname", "github.com", "graphql", "--input", "-") to payload
}

/** Execute a validated `MOVE` through [executeBoardMoveTwoStep] using GraphQL add+move commands. */
internal fun executeBoardMoveRecord(
  record: IssueChangeRecord,
  meta: IssueBoardMeta,
  targetColumn: String,
  persist: (IssueChangeRecord) -> Unit,
  mask: (String) -> String = { it },
  stillAllowed: () -> String? = { null },
  runner: (args: List<String>, stdin: String?) -> Pair<GhCommandOutput?, GhFailure>,
): IssueChangeRecord {
  fun refuseMove(reason: String): IssueChangeRecord {
    val failed = record.copy(
      status = IssueChangeStatus.FAILED_NOT_SENT,
      resultLine = reason,
      canTryAgain = false,
      bodyShown = record.bodyShown?.take(200),
    )
    persist(failed)
    return failed
  }
  val boardId = record.boardId
  if (boardId.isNullOrBlank() || meta.boardId != boardId) {
    return refuseMove("Not moved. The project's board does not match the confirmed card.")
  }
  if (record.toColumn != null && targetColumn != record.toColumn) {
    return refuseMove("Not moved. The column changed after confirmation.")
  }
  if (record.contentHash.isNotEmpty() &&
      changeContentHash(record.act, record.number, record.title, record.bodyShown, record.labels, targetColumn, record.labelsPresent) != record.contentHash) {
    return refuseMove("Not moved. The move details changed after confirmation.")
  }
  if (maskSecrets(maskBearer(withoutSecrets(mask(targetColumn), emptyList()))) != targetColumn) {
    return refuseMove("Not moved. The column holds what looks like a password or a key.")
  }
  val fieldId = meta.fieldId
  val optionId = meta.columnOptionIds[targetColumn]
  if (fieldId.isNullOrBlank() || optionId.isNullOrBlank()) {
    return refuseMove("Not moved. The board does not have column '$targetColumn' or a Status field.")
  }
  return executeBoardMoveTwoStep(
    record = record,
    existingItemId = meta.cardId,
    targetColumn = targetColumn,
    persist = persist,
    stillAllowed = stillAllowed,
    addCard = {
      val issueNodeId = meta.issueNodeId
      if (issueNodeId.isNullOrBlank()) {
        null to GhFailure.OTHER
      }
      else {
        val (args, stdin) = buildBoardAddCardCommand(boardId, issueNodeId)
        val (res, fail) = runner(args, stdin)
        if (res == null || fail != GhFailure.NONE) {
          null to fail
        }
        else {
          val root = runCatching { BOARD_JSON.parseToJsonElement(res.stdout).jsonObject }.getOrNull()
          if (root == null || "errors" in root) {
            null to GhFailure.OTHER
          }
          else {
            val itemId = runCatching {
              root["data"]?.jsonObject
                ?.get("addProjectV2ItemById")?.jsonObject
                ?.get("item")?.jsonObject
                ?.get("id")?.jsonPrimitive?.content
            }.getOrNull()
            if (itemId.isNullOrBlank()) null to GhFailure.OTHER else itemId to GhFailure.NONE
          }
        }
      }
    },
    moveCard = { itemId ->
      val (args, stdin) = buildBoardMoveCardCommand(boardId, itemId, fieldId, optionId)
      val (res, fail) = runner(args, stdin)
      if (res == null || fail != GhFailure.NONE) fail
      else {
        val root = runCatching { BOARD_JSON.parseToJsonElement(res.stdout).jsonObject }.getOrNull()
        if (root == null || "errors" in root) {
          GhFailure.OTHER
        }
        else {
          val updatedId = runCatching {
            root["data"]?.jsonObject
              ?.get("updateProjectV2ItemFieldValue")?.jsonObject
              ?.get("projectV2Item")?.jsonObject
              ?.get("id")?.jsonPrimitive?.content
          }.getOrNull()
          if (updatedId != itemId) GhFailure.OTHER else GhFailure.NONE
        }
      }
    },
  )
}
