package j3.projects

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class J3ProjectsTest {
  @Test
  fun `added projects persist and duplicates and trailing slashes collapse`() = withTempHome {
    val projects = J3Projects()
    projects.add("/x/alpha")
    projects.add("/x/alpha/")
    projects.add("/x/beta/../beta")
    assertEquals(listOf("/x/alpha", "/x/beta"), J3Projects().list())
  }

  @Test
  fun `removed projects are gone`() = withTempHome {
    val projects = J3Projects()
    projects.add("/x/alpha")
    projects.add("/x/beta")
    projects.remove("/x/alpha/")
    assertEquals(listOf("/x/beta"), J3Projects().list())
  }

  @Test
  fun `an unreadable projects file reads as empty and is kept until the next add`() = withTempHome { home ->
    Files.createDirectories(home)
    val file = home.resolve("projects.json")
    Files.writeString(file, "not json")
    val projects = J3Projects()
    assertTrue(projects.list().isEmpty())
    assertEquals("not json", Files.readString(file))
    projects.add("/x/alpha")
    assertEquals(listOf("/x/alpha"), J3Projects().list())
  }

  @Test
  fun `an add says whether the folder is new to the list`() = withTempHome {
    val projects = J3Projects()
    assertEquals(true, projects.add("/x/alpha"))
    assertEquals(false, projects.add("/x/alpha/"))
    projects.remove("/x/alpha")
    assertEquals(true, projects.add("/x/alpha"))
  }

  @Test
  fun `j3's own workspace folder is never listed as a project, even when the file names it`() = withTempHome { home ->
    Files.createDirectories(home)
    val workspace = home.resolve("workspace").toString()
    Files.writeString(home.resolve("projects.json"), "[\"$workspace\",\"/x/alpha\"]")
    assertEquals(listOf("/x/alpha"), J3Projects().list())
    assertEquals(false, J3Projects().add("$workspace/"))
    assertEquals(listOf("/x/alpha"), J3Projects().list())
  }

  @Test
  fun `projects added at once from two windows are all kept`() = withTempHome {
    val threads = (0 until 8).map { window ->
      Thread { repeat(25) { J3Projects().add("/x/w$window-$it") } }
    }
    val failed = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
    threads.forEach { it.setUncaughtExceptionHandler { _, e -> failed.set(e) }; it.start() }
    threads.forEach { it.join() }
    assertEquals(null, failed.get()?.javaClass?.simpleName)
    assertEquals(200, J3Projects().list().size)
  }
}
