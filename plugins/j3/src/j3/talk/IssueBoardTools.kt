package j3.talk

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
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
  /** Whose board it is, as GitHub names them. */
  val owner: String? = null,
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
  /** Notes that the record it gets is on its way, if it may go. */
  claim: (sending: IssueChangeRecord) -> IssueClaim = { IssueClaim.Goes },
): IssueChangeRecord {
  if (record.status != IssueChangeStatus.PENDING_CARD) return record
  notClaimed(record, claim(record.copy(status = IssueChangeStatus.SENDING, underway = false)), persist)?.let { return it }
  stillAllowed()?.let { refusal ->
    val failed = record.copy(
      status = IssueChangeStatus.FAILED_NOT_SENT,
      resultLine = issueWord("end.notMoved", refusal),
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
        resultLine = issueWord(if (unclear) "unknown.add" else "end.notAdded", record.number ?: ""),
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
      resultLine = issueWord("end.half", record.number ?: "", targetColumn) + " " + refusal,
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
        issueWord("unknown.half", record.number ?: "", targetColumn)
      }
      else {
        issueWord("end.half", record.number ?: "", targetColumn)
      },
      canTryAgain = false,
    )
    persist(partial)
    return partial
  }
  val done = afterStep1.copy(
    status = IssueChangeStatus.SUCCEEDED,
    toColumn = targetColumn,
    resultLine = doneWords(IssueAct.MOVE, record.number, null, targetColumn),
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

private const val BOARD_FIELDS_PAGE = 100
private const val BOARD_ITEMS_PAGE = 100

private fun parseBoardNodes(nodes: JsonArray, fallbackOwner: String, linkedToRepo: Boolean): List<GitHubBoardOption> =
  nodes.mapNotNull { el ->
    val node = el as? JsonObject ?: return@mapNotNull null
    if ((node["closed"] as? JsonPrimitive)?.booleanOrNull != false) return@mapNotNull null
    if ((node["viewerCanUpdate"] as? JsonPrimitive)?.booleanOrNull != true) return@mapNotNull null
    val id = node["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
    val title = node["title"]?.jsonPrimitive?.content ?: return@mapNotNull null
    val boardOwner = (node["owner"] as? JsonObject)?.get("login")?.jsonPrimitive?.content ?: fallbackOwner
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
      linkedToRepo = linkedToRepo,
      columns = cols,
      hasStatusField = cols.isNotEmpty(),
    )
  }

private fun boardSelection(): String = """
  nodes {
    id
    title
    closed
    viewerCanUpdate
    owner { ... on Organization { login } ... on User { login } }
    items { totalCount }
    fields(first: $BOARD_FIELDS_PAGE) {
      nodes {
        ... on ProjectV2SingleSelectField {
          name
          options { name }
        }
      }
    }
  }
""".trimIndent()

/**
 * Read-only GraphQL queries listing open, writable GitHub Projects v2 boards from:
 * 1) `repository.projectsV2` (`linkedToRepo = true`),
 * 2) `organization(login: $owner).projectsV2` (`linkedToRepo = false`),
 * 3) `viewer.projectsV2` (`linkedToRepo = false`).
 * One source failing does not hide the others; duplicate board IDs keep `linkedToRepo = true`.
 */
internal fun fetchGitHubBoards(
  repo: String,
  runner: (args: List<String>, stdin: String?) -> Pair<GhCommandOutput?, GhFailure>,
): Pair<List<GitHubBoardOption>, GhFailure> {
  val (owner, name) = splitOwnerRepo(repo) ?: return emptyList<GitHubBoardOption>() to GhFailure.OTHER
  val sel = boardSelection()
  val sources = listOf(
    Triple(
      buildJsonObject {
        put("query", "query(\$owner: String!, \$name: String!) { repository(owner: \$owner, name: \$name) { projectsV2(first: $BOARDS_MAX) { $sel } } }")
        put("variables", buildJsonObject { put("owner", owner); put("name", name) })
      }.toString(),
      true,
    ) { data: JsonObject -> ((data["repository"] as? JsonObject)?.get("projectsV2") as? JsonObject)?.get("nodes") as? JsonArray },
    Triple(
      buildJsonObject {
        put("query", "query(\$owner: String!) { organization(login: \$owner) { projectsV2(first: $BOARDS_MAX) { $sel } } }")
        put("variables", buildJsonObject { put("owner", owner) })
      }.toString(),
      false,
    ) { data: JsonObject -> ((data["organization"] as? JsonObject)?.get("projectsV2") as? JsonObject)?.get("nodes") as? JsonArray },
    Triple(
      buildJsonObject {
        put("query", "query { viewer { projectsV2(first: $BOARDS_MAX) { $sel } } }")
      }.toString(),
      false,
    ) { data: JsonObject -> ((data["viewer"] as? JsonObject)?.get("projectsV2") as? JsonObject)?.get("nodes") as? JsonArray },
  )

  val byId = LinkedHashMap<String, GitHubBoardOption>()
  var anySucceeded = false
  var lastFailure = GhFailure.OTHER
  for ((payload, linked, extract) in sources) {
    val (res, fail) = runner(listOf("api", "--hostname", "github.com", "graphql", "--input", "-"), payload)
    if (res == null || fail != GhFailure.NONE) {
      lastFailure = if (fail == GhFailure.NONE) GhFailure.OTHER else fail
      continue
    }
    val root = runCatching { BOARD_JSON.parseToJsonElement(res.stdout).jsonObject }.getOrNull()
    if (root == null) {
      lastFailure = GhFailure.OTHER
      continue
    }
    if ("errors" in root) {
      lastFailure = classifyGhFailure(root["errors"].toString())
      continue
    }
    val data = root["data"] as? JsonObject
    val nodes = data?.let(extract)
    if (nodes == null) {
      lastFailure = GhFailure.OTHER
      continue
    }
    anySucceeded = true
    for (board in parseBoardNodes(nodes, owner, linked)) {
      val existing = byId[board.id]
      if (existing == null || (!existing.linkedToRepo && board.linkedToRepo)) {
        byId[board.id] = board
      }
    }
  }
  if (!anySucceeded) return emptyList<GitHubBoardOption>() to lastFailure
  return orderBoards(byId.values.toList()) to GhFailure.NONE
}

/**
 * Batch read-only GraphQL query loading Status columns for all [numbers] on one `issue_list` page.
 * Makes no GraphQL call when no board is chosen or [numbers] is empty.
 */
internal fun fetchIssuesBoardColumns(
  repo: String,
  numbers: List<Int>,
  choice: ProjectBoardChoice?,
  runner: (args: List<String>, stdin: String?) -> Pair<GhCommandOutput?, GhFailure>,
): Pair<Map<Int, String>, GhFailure> {
  if (choice == null || choice.none || choice.boardId.isNullOrBlank() || numbers.isEmpty()) {
    return emptyMap<Int, String>() to GhFailure.NONE
  }
  val boardId = choice.boardId
  val (owner, name) = splitOwnerRepo(repo) ?: return emptyMap<Int, String>() to GhFailure.OTHER
  val aliases = numbers.distinct().joinToString("\n") { num ->
    """i_$num: issue(number: $num) { projectItems(first: $BOARD_ITEMS_PAGE) { pageInfo { hasNextPage } nodes { project { id } fieldValueByName(name: "Status") { ... on ProjectV2ItemFieldSingleSelectValue { name } } } } }"""
  }
  val payload = buildJsonObject {
    put("query", "query(\$owner: String!, \$name: String!) { repository(owner: \$owner, name: \$name) { $aliases } }")
    put("variables", buildJsonObject { put("owner", owner); put("name", name) })
  }.toString()
  val (res, fail) = runner(listOf("api", "--hostname", "github.com", "graphql", "--input", "-"), payload)
  if (res == null || fail != GhFailure.NONE) return emptyMap<Int, String>() to fail
  val root = runCatching { BOARD_JSON.parseToJsonElement(res.stdout).jsonObject }.getOrNull()
    ?: return emptyMap<Int, String>() to GhFailure.OTHER
  val repoNode = (root["data"] as? JsonObject)?.get("repository") as? JsonObject
  if ("errors" in root && repoNode == null) {
    return emptyMap<Int, String>() to classifyGhFailure(root["errors"].toString())
  }
  if (repoNode == null) return emptyMap<Int, String>() to GhFailure.OTHER
  val columns = LinkedHashMap<Int, String>()
  var partialFailure = GhFailure.NONE
  if ("errors" in root) partialFailure = classifyGhFailure(root["errors"].toString())
  for (num in numbers.distinct()) {
    val conn = (repoNode["i_$num"] as? JsonObject)?.get("projectItems") as? JsonObject ?: continue
    val items = conn["nodes"] as? JsonArray ?: continue
    val hasNext = (conn["pageInfo"] as? JsonObject)?.get("hasNextPage")?.jsonPrimitive?.booleanOrNull == true
    val item = items.mapNotNull { it as? JsonObject }
      .firstOrNull { (it["project"] as? JsonObject)?.get("id")?.jsonPrimitive?.content == boardId }
    if (item == null) {
      if (hasNext) partialFailure = GhFailure.OTHER
      continue
    }
    val col = (item["fieldValueByName"] as? JsonObject)?.get("name")?.jsonPrimitive?.content ?: continue
    columns[num] = col
  }
  return columns to partialFailure
}

/**
 * Read-only GraphQL query loading the configured board's Status field/columns and issue #[number]'s card position.
 * Uses `first: 100` with `pageInfo { hasNextPage }` and fails with [GhFailure.OTHER] if a page boundary hides the target.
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
          projectItems(first: $BOARD_ITEMS_PAGE) {
            pageInfo { hasNextPage }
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
          fields(first: $BOARD_FIELDS_PAGE) {
            pageInfo { hasNextPage }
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
  val itemsConn = issue["projectItems"] as? JsonObject ?: return null to GhFailure.OTHER
  val projectItems = itemsConn["nodes"] as? JsonArray ?: return null to GhFailure.OTHER
  val itemsHasNext = (itemsConn["pageInfo"] as? JsonObject)?.get("hasNextPage")?.jsonPrimitive?.booleanOrNull == true
  val itemNode = projectItems
    .mapNotNull { it as? JsonObject }
    .firstOrNull { (it["project"] as? JsonObject)?.get("id")?.jsonPrimitive?.content == boardId }
  if (itemNode == null && itemsHasNext) {
    return null to GhFailure.OTHER
  }
  val cardId = itemNode?.get("id")?.jsonPrimitive?.content
  val column = (itemNode?.get("fieldValueByName") as? JsonObject)?.get("name")?.jsonPrimitive?.content

  val fieldsConn = (data["node"] as? JsonObject)?.get("fields") as? JsonObject ?: return null to GhFailure.OTHER
  val fieldNodes = fieldsConn["nodes"] as? JsonArray ?: return null to GhFailure.OTHER
  val fieldsHasNext = (fieldsConn["pageInfo"] as? JsonObject)?.get("hasNextPage")?.jsonPrimitive?.booleanOrNull == true
  val statusField = fieldNodes
    .mapNotNull { it as? JsonObject }
    .firstOrNull { (it["name"] as? JsonPrimitive)?.content.equals("Status", ignoreCase = true) }
  if (statusField == null && fieldsHasNext) {
    return null to GhFailure.OTHER
  }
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
  claim: (sending: IssueChangeRecord) -> IssueClaim = { IssueClaim.Goes },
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
    return refuseMove(issueWord("end.moveBoard"))
  }
  if (record.toColumn != null && targetColumn != record.toColumn) {
    return refuseMove(issueWord("end.moveChanged"))
  }
  if (record.contentHash.isNotEmpty() &&
      changeContentHash(record.act, record.number, record.title, record.bodyShown, record.labels, targetColumn, record.labelsPresent) != record.contentHash) {
    return refuseMove(issueWord("end.moveChanged"))
  }
  if (maskSecrets(maskBearer(withoutSecrets(mask(targetColumn), emptyList()))) != targetColumn) {
    return refuseMove(issueWord("end.secretMove"))
  }
  val fieldId = meta.fieldId
  val optionId = meta.columnOptionIds[targetColumn]
  if (fieldId.isNullOrBlank() || optionId.isNullOrBlank()) {
    return refuseMove(issueWord("end.noSuchColumn", targetColumn))
  }
  // No other command of gh stands between the claim and the two of the move.
  return synchronized(oneGhAtATime) { executeBoardMoveTwoStep(
    record = record,
    existingItemId = meta.cardId,
    targetColumn = targetColumn,
    persist = persist,
    stillAllowed = stillAllowed,
    claim = claim,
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
  ) }
}
