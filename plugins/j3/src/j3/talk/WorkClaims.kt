package j3.talk

import j3.projects.safeLine
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path

internal const val TOOL_SCOPE = "work_scope"
internal const val TOOL_CLAIM = "claim_work"
internal val workTools = setOf(TOOL_SCOPE, TOOL_CLAIM)
internal val workResources = listOf("test-runner", "build", "dev-server", "packaging")
internal const val CLAIM_MS = 15 * 60_000L
private const val OWNER_LIMIT = 16
private const val PROJECT_LIMIT = 128

internal data class WorkTarget(val value: String, val resource: Boolean) {
  fun overlaps(other: WorkTarget): Boolean {
    if (resource || other.resource) return this == other
    // Flag possible collisions on case-insensitive volumes too.
    return value.equals(other.value, true) || value.startsWith(other.value + "/", true) || other.value.startsWith(value + "/", true)
  }
}

internal data class WorkRequest(val targets: Set<WorkTarget>, val release: Boolean)

internal fun workRequest(name: String, args: JsonObject, root: Path, mask: (String) -> String): WorkRequest? {
  if (name == TOOL_SCOPE) return if (args.isEmpty()) WorkRequest(emptySet(), false) else null
  if (name != TOOL_CLAIM || args.keys.any { it !in setOf("paths", "resources", "release") }) return null
  val release = if ("release" in args) (args["release"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: return null else false
  val targets = mutableSetOf<WorkTarget>()
  for (field in listOf("paths", "resources")) {
    val array = args[field] ?: continue
    if (array !is JsonArray || array.size > OWNER_LIMIT) return null
    for (entry in array) {
      val value = (entry as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
      val resource = field == "resources"
      if (resource) {
        if (value !in workResources) return null
      }
      else {
        if (value.length !in 1..256 || value != value.trim() || value.any { it.isISOControl() || it == '\\' || it == ':' }) return null
        if (safeLine(maskBearer(withoutSecrets(mask(value), emptyList()))) != value) return null
        var file = root
        for (part in value.split('/')) {
          if (part.isBlank() || part == "." || part == ".." || part.equals(".git", true)) return null
          file = file.resolve(part)
          if (Files.isSymbolicLink(file)) return null
        }
      }
      targets += WorkTarget(value, resource)
    }
  }
  if (targets.size > OWNER_LIMIT || targets.isEmpty() && !release) return null
  return WorkRequest(targets, release)
}

internal data class WorkOwner(val project: String, val root: String, val id: String, val turn: Long?, val workDir: String)

/** The service lock protects this in-memory list. Only the owning thread can renew or release a claim. */
internal class WorkClaims {
  private data class Claim(val owner: WorkOwner, val target: WorkTarget, val expires: Long) {
    fun json() = buildJsonObject {
      put("owner", owner.id)
      put(if (target.resource) "resource" else "path", target.value)
      put("expiresAt", expires)
    }
  }

  private val active = mutableListOf<Claim>()

  fun forget(id: String) { active.removeAll { it.owner.id == id } }
  fun clearProject(project: String) { active.removeAll { it.owner.project == project } }

  fun apply(
    owner: WorkOwner, checkout: WorkCheckout, base: String?, request: WorkRequest, now: Long, alive: (WorkOwner) -> Boolean,
  ): JsonObject? {
    active.removeAll { it.expires <= now || it.owner.id == owner.id && it.owner != owner || !alive(it.owner) }
    val mine = active.filter { it.owner == owner }
    val selected = mine.filter { it.target in request.targets || request.release && request.targets.isEmpty() }
    if (!request.release) {
      val extra = request.targets.size - selected.size
      if (mine.size + extra > OWNER_LIMIT || active.count { it.owner.project == owner.project } + extra > PROJECT_LIMIT) return null
    }
    active.removeAll(selected.toSet())
    if (!request.release) for (target in request.targets) active += Claim(owner, target, now + CLAIM_MS)
    val visible = active.filter { it.owner.project == owner.project && (it.target.resource || it.owner.root == owner.root) }
    val held = visible.filter { it.owner == owner }
    val overlaps = visible.filter { other -> other.owner != owner && held.any { it.target.overlaps(other.target) } }
    return buildJsonObject {
      put("advisory", true)
      put("owner", owner.id)
      put("repository", owner.project)
      put("worktree", checkout.root)
      put("branch", checkout.branch)
      put("baseRevision", base ?: checkout.revision)
      put("head", checkout.revision)
      put("claims", JsonArray(visible.map { it.json() }))
      put("overlaps", JsonArray(overlaps.map { it.json() }))
    }
  }
}
