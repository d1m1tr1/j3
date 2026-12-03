package j3.threads

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * The right of one j3 process to use a home folder. The lock is a file lock on `<home>/run/home.lock`, so the system
 * gives it back when the process ends, also when it crashes. Close it to free the home for another process.
 */
class HomeLock private constructor(private val channel: FileChannel, private val lock: FileLock) : AutoCloseable {
  override fun close() {
    try {
      lock.release()
    }
    catch (_: IOException) {
      // The channel is closed next, which frees the lock too.
    }
    channel.close()
  }

  companion object {
    /** The lock on [home], or null when this or another process holds it. */
    fun take(home: Path): HomeLock? {
      val file = Files.createDirectories(home.resolve("run")).resolve("home.lock")
      val channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
      var lock: FileLock? = null
      try {
        lock = try {
          channel.tryLock()
        }
        catch (_: OverlappingFileLockException) {
          null
        }
        return lock?.let { HomeLock(channel, it) }
      }
      finally {
        if (lock == null) closeQuietly(channel)
      }
    }

    private fun closeQuietly(channel: FileChannel) {
      try {
        channel.close()
      }
      catch (_: IOException) {
        // Nothing more can be done for a channel that does not close.
      }
    }
  }
}

/** What the user reads when [home] is in use by another j3. */
fun homeInUseMessage(home: Path): String = "Another j3 is open on $home. Close it, then start j3 again."

/** Thrown when the home is in use by another j3: the app is on its way out, and no store is made. */
class HomeInUseException(home: Path) : IllegalStateException(homeInUseMessage(home))

/**
 * The ownership of one home by this process. [ensureOwned] takes the lock the first time and keeps it until [close], or
 * until the process ends: the system frees the lock then, also after a crash. [onRefused] runs once, when the lock is
 * refused, and every call after that throws [HomeInUseException].
 */
class HomeOwner(private val home: () -> Path, private val onRefused: (Path) -> Unit) : AutoCloseable {
  private var lock: HomeLock? = null
  private var refused = false

  /** Takes the lock when this owner has none yet. Throws [HomeInUseException] when another j3 holds the home. */
  @Synchronized
  fun ensureOwned() {
    if (lock != null) return
    val path = home()
    lock = HomeLock.take(path)
    if (lock != null) return
    if (!refused) {
      refused = true
      onRefused(path)
    }
    throw HomeInUseException(path)
  }

  @Synchronized
  override fun close() {
    lock?.close()
    lock = null
  }
}

/**
 * The home of this app, owned for the whole process: the lock is the process's for its whole life, never released by
 * j3, and the system frees it when the process ends. When another j3 holds the home, a dialog says so and the app
 * quits without saving.
 */
object HomeGuard {
  private val owner = HomeOwner(j3.J3Paths::home, ::refuse)

  /** Throws [HomeInUseException] unless this process owns the home. Call it before anything writes to the home. */
  fun ensureOwned() = owner.ensureOwned()

  /**
   * Turns saving off, tells the user that another j3 holds [home], and quits without saving. Saving goes off first and
   * at once, so that no save can run later in this process. The dialog is shown here when this is the UI thread, so that
   * the thread does no other start-up work while it is open; on another thread it is shown through `invokeLater`.
   * Residual risk: the platform may still open a recent or command-line project in the background while the dialog is
   * open. The writers of j3 refuse through [ensureOwned], and the platform cannot save because saving is off.
   */
  private fun refuse(home: Path) {
    val app = com.intellij.openapi.application.ex.ApplicationManagerEx.getApplicationEx()
    app.setSaveAllowed(false)
    val quit = {
      com.intellij.openapi.ui.Messages.showErrorDialog(homeInUseMessage(home), "j3")
      // FORCE_EXIT and EXIT_CONFIRMED skip the questions. SAVE is left out: this process owns nothing in the home.
      app.exit(com.intellij.openapi.application.ex.ApplicationEx.FORCE_EXIT or com.intellij.openapi.application.ex.ApplicationEx.EXIT_CONFIRMED, 0)
    }
    if (app.isDispatchThread) quit() else app.invokeLater(quit, com.intellij.openapi.application.ModalityState.any())
  }
}
