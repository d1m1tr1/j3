package j3

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** Runs [block] with the `j3.home` system property set to [value], then restores whatever was there before. */
fun <T> withHome(value: String, block: () -> T): T {
  val previous = System.getProperty("j3.home")
  System.setProperty("j3.home", value)
  try {
    return block()
  }
  finally {
    if (previous == null) System.clearProperty("j3.home") else System.setProperty("j3.home", previous)
  }
}

/** Runs [block] with a fresh temporary directory as the j3 home, so a test never touches the real `~/.j3`. */
@OptIn(ExperimentalPathApi::class)
fun <T> withTempHome(block: (Path) -> T): T {
  val dir = Files.createTempDirectory("j3-home")
  try {
    return withHome(dir.toString()) { block(dir) }
  }
  finally {
    dir.deleteRecursively()
  }
}
