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
      val lock = try {
        channel.tryLock()
      }
      catch (_: OverlappingFileLockException) {
        null
      }
      catch (e: Throwable) {
        channel.close()
        throw e
      }
      if (lock == null) {
        channel.close()
        return null
      }
      return HomeLock(channel, lock)
    }
  }
}

/** What the user reads when [home] is in use by another j3. */
fun homeInUseMessage(home: Path): String = "Another j3 is open on $home. Close it, then start j3 again."

/** Thrown when the home is in use by another j3: the app is on its way out, and no store is made. */
class HomeInUseException(home: Path) : IllegalStateException(homeInUseMessage(home))
