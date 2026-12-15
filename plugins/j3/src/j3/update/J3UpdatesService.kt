package j3.update

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path

/*
 * The one look and the one download of a new version of j3 (issue #18), kept by the app: a window that closes and
 * opens again shows the same state. Nothing here runs on the UI thread.
 */

/** What Check for Updates is doing, or found. */
sealed interface UpdateState {
  data object Idle : UpdateState
  data object Off : UpdateState
  data object Looking : UpdateState
  data class Answer(val look: Look) : UpdateState
  data class Downloading(val release: Release, val done: Long, val size: Long) : UpdateState
  data class Proving(val release: Release) : UpdateState
  data class Ready(val release: Release, val file: Path, val proofs: List<ProofResult>) : UpdateState
  /** A download or its proofs failed: the [words], the [proofs] made so far, and the files to try again with. */
  data class Failed(val release: Release?, val words: String, val proofs: List<ProofResult> = emptyList(), val asset: Pair<Asset, Asset>? = null) : UpdateState
}

/** Calls made 8: the words of a proof that failed. */
fun proofFailedWords(proof: Proof): String = "j3 deleted the download: ${proof.line} failed."

/**
 * The look and the download. [on] is the switch, read at each press; [look] asks GitHub; [download] gets the file of a
 * release to its `.part` (with the bytes so far); [proofs] proves it; [place] gives the proven `.part` its final name
 * and returns it, or null when it could not. Each runs in [scope], off the UI thread.
 */
class J3Updates(
  private val scope: CoroutineScope,
  private val on: suspend () -> Boolean,
  private val look: suspend () -> Look,
  private val download: suspend (Release, Pair<Asset, Asset>, (Long) -> Unit) -> Downloaded,
  private val proofs: suspend (Release, Pair<Asset, Asset>, Downloaded.Done) -> List<ProofResult>,
  private val place: suspend (Release, Asset, Path, OwnFile?) -> Path?,
  /** Where the work runs: the IO threads in the app, a test's own in a test. */
  private val io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
) {
  private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
  val state: StateFlow<UpdateState> = _state

  private val lock = Any()

  /** The look or the download that runs. Under [lock]. */
  private var job: Job? = null

  /**
   * The press of the entry, and `Try again` of a look: looks unless a look, a download or a proof runs, or a proven file
   * is there (Calls made 10). A ready file that was taken away meanwhile is looked for again.
   */
  fun check() {
    synchronized(lock) {
      // A stopped download that still ends its proofs or its cleanup counts as running.
      if (job?.isCompleted == false) return
      val now = _state.value
      job = scope.launch(io) {
        if (now is UpdateState.Ready && Files.isRegularFile(now.file)) return@launch
        if (!on()) {
          _state.value = UpdateState.Off
          return@launch
        }
        _state.value = UpdateState.Looking
        val found = try {
          look()
        }
        catch (e: kotlinx.coroutines.CancellationException) {
          throw e
        }
        catch (_: Exception) {
          Look.Failed(GITHUB_HOST)
        }
        _state.value = UpdateState.Answer(found)
      }
    }
  }

  /** `Download` of a newer release, or `Try again` of a download that stopped. One at a time. */
  fun download() {
    synchronized(lock) {
      if (job?.isCompleted == false) return
      val (release, asset) = when (val now = _state.value) {
        is UpdateState.Answer -> (now.look as? Look.Newer)?.let { newer -> newer.asset?.let { newer.release to it } }
        is UpdateState.Failed -> now.release?.let { release -> now.asset?.let { release to it } }
        else -> null
      } ?: return
      _state.value = UpdateState.Downloading(release, 0, asset.first.size)
      job = scope.launch(io) { downloadNow(release, asset) }
    }
  }

  private suspend fun downloadNow(release: Release, asset: Pair<Asset, Asset>) {
    var part: Path? = null
    var own: OwnFile? = null
    var placed = false
    try {
      val got = download(release, asset) { done -> _state.update { if (it is UpdateState.Downloading && it.release == release) it.copy(done = done) else it } }
      // The part is j3's from here on, also when a Cancel comes now: the cleanup knows it, and only it.
      if (got is Downloaded.Done) {
        part = got.part
        // What the downloader made and holds, not what is at the path now.
        own = got.own
      }
      // A Cancel meanwhile: nothing more is done or said.
      currentCoroutineContext().ensureActive()
      when (got) {
        is Downloaded.Stopped -> _state.value = UpdateState.Idle
        is Downloaded.Failed -> _state.value = UpdateState.Failed(release, got.words, asset = asset)
        is Downloaded.Done -> {
          _state.value = UpdateState.Proving(release)
          val results = proofs(release, asset, got)
          currentCoroutineContext().ensureActive()
          val failed = results.filterIsInstance<ProofResult.Failed>().firstOrNull()
          if (failed != null) {
            _state.value = UpdateState.Failed(release, proofFailedWords(failed.proof), results)
            return
          }
          currentCoroutineContext().ensureActive()
          val file = place(release, asset.first, got.part, own)
          if (file == null) {
            _state.value = UpdateState.Failed(release, DOWNLOADS_NOT_WRITTEN, asset = asset)
            return
          }
          // One step with Cancel: a Cancel that came while the name was given takes the file back, and stays Idle.
          val me = currentCoroutineContext()[Job]
          val kept = synchronized(lock) {
            (me?.isActive == true).also { if (it) _state.value = UpdateState.Ready(release, file, results) }
          }
          if (!kept) deleteIfOurs(file, own)
          placed = true
        }
      }
    }
    finally {
      // A stop while the proofs run, a failed proof, a name that could not be given: the `.part` goes.
      // Then j3 lets the file go, in each end: only after the delete, so that no other file can have its key before.
      withContext(NonCancellable) {
        if (!placed) part?.let { deleteIfOurs(it, own) }
        own?.close()
      }
    }
  }

  /** `Cancel`: stops the download or the proofs and deletes the `.part`. Nothing else is stopped. */
  fun cancel() {
    synchronized(lock) {
      val now = _state.value
      if (now !is UpdateState.Downloading && now !is UpdateState.Proving) return
      _state.value = UpdateState.Idle
      job?.cancel()
    }
  }

  /** The end of the app: what runs is stopped, and its `.part` deleted (Calls made 12). */
  fun stop() {
    synchronized(lock) { job }?.cancel()
  }
}

/** For a dev run: a release server of the test, a downloads folder under /tmp, the own version, the proofs' runner and team. */
internal object J3UpdateDev {
  @Volatile var address: String? = null
  @Volatile var downloads: Path? = null
  @Volatile var own: String? = null
  @Volatile var runner: Runner? = null
  @Volatile var team: String? = null
  @Volatile var requireHttps: Boolean = true
}

/** The app's [J3Updates], living on when its window closes. */
@Service(Service.Level.APP)
class J3UpdatesService(internal val scope: CoroutineScope) : Disposable {
  val updates: J3Updates = J3Updates(
    scope,
    // The settings as stored: a press before they were read waits for them, and never takes the default for them.
    on = { j3.settings.J3SettingsService.getInstance().loadedValues().j3VersionLook },
    look = {
      val dev = J3UpdateDev.address
      val fetch = j3.agents.NewestFetch(requireHttps = dev == null || J3UpdateDev.requireHttps, timeoutMs = 10_000, maxBytes = 1 shl 20, accept = GITHUB_JSON)
      lookForRelease(dev ?: RELEASES_LATEST_API, J3UpdateDev.own ?: j3.J3Version.own, currentOs(), System.getProperty("os.arch").orEmpty(), { fetch.fetch(it) }, System::currentTimeMillis)
    },
    download = { release, asset, progress -> loader().get(asset.first, release.version, downloadsFolder(), partName(release, asset.first), progress) },
    proofs = { release, asset, done ->
      val text = loader().text(asset.second)
      val sum = text?.let { sha256Line(it, asset.first.name) }
      val runner = J3UpdateDev.runner ?: ProcessRunner
      val team = if (J3UpdateDev.runner != null) J3UpdateDev.team?.let { OwnTeam.Team(it) } ?: OwnTeam.ByHand else ownTeam(runner, ownBundle(Path.of(com.intellij.openapi.application.PathManager.getHomePath())))
      // A Cancel interrupts the programs and the hash: they stop, and the part goes.
      kotlinx.coroutines.runInterruptible(Dispatchers.IO) { prove(done.part, done.sha256, asset.first, sum, currentOs(), team, runner) }
    },
    place = { release, asset, part, ours -> placeFile(part, asset, release.version, ours) },
  )

  private fun loader(): ReleaseDownload {
    val dev = J3UpdateDev.address
    return if (dev == null) ReleaseDownload()
    else {
      val host = runCatching { java.net.URI(dev).host }.getOrNull().orEmpty()
      ReleaseDownload(requireHttps = J3UpdateDev.requireHttps, hosts = setOf(host), firstHost = host)
    }
  }

  override fun dispose() {
    updates.stop()
  }

  companion object {
    fun getInstance(): J3UpdatesService = ApplicationManager.getApplication().getService(J3UpdatesService::class.java)
  }
}

/** The Downloads folder, or the dev run's folder under /tmp. */
internal fun downloadsFolder(): Path = J3UpdateDev.downloads ?: Path.of(System.getProperty("user.home"), "Downloads")

/** The name the download takes while it runs: the first free final name ([downloadName]). */
private fun partName(release: Release, asset: Asset): String =
  downloadName(asset, release.version) { Files.exists(downloadsFolder().resolve(it)) } ?: asset.name

/**
 * Gives the proven [part] its final name (Calls made 4): the first free one, made as a new link that never replaces
 * anything, then the `.part` goes; when that name was taken meanwhile, the next free one is tried once. Only the file
 * that j3 wrote and holds, [own], gets a name: one put in its place gets none. Null when none could be given.
 */
internal fun placeFile(part: Path, asset: Asset, version: String, own: OwnFile?): Path? {
  val folder = part.parent ?: return null
  if (own == null || !own.isAt(part)) return null
  repeat(2) {
    val name = downloadName(asset, version) { Files.exists(folder.resolve(it), java.nio.file.LinkOption.NOFOLLOW_LINKS) } ?: return null
    val target = folder.resolve(name)
    try {
      Files.createLink(target, part)
    }
    catch (_: java.nio.file.FileAlreadyExistsException) {
      return@repeat
    }
    catch (_: Exception) {
      return null
    }
    // The name is of the file that was proven, or it goes again.
    if (!own.isAt(target)) {
      runCatching { Files.delete(target) }
      return null
    }
    deleteIfOurs(part, own)
    return target
  }
  return null
}
