package j3

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions

/** A folder or file for its owner alone on Windows: the rules with a stand-in for Windows, then Windows itself. */
class WindowsOwnerOnlyTest {
  private val me = "S-1-5-21-1-2-3-1001"

  /** A disk that says [has] after a change, for the rights it was given. */
  private class Disk(val me: String, val has: (String) -> String = { it }) : OwnerDisk {
    val given = mutableListOf<String>()
    override fun user() = me
    override fun make(path: Path, folder: Boolean, rights: String) {
      given += rights
      if (folder) Files.createDirectory(path) else Files.createFile(path)
    }
    override fun close(path: Path, kind: OwnKind, rights: String): String {
      given += rights
      return has(rights)
    }
    override fun inItsWords(rights: String) = rights
  }

  @Test
  fun `the one entry is the user, closed to the folder above, and a folder gives it on`() {
    assertEquals("O:${me}D:P(A;;FA;;;$me)", aloneRights(me, folder = false))
    assertEquals("O:${me}D:P(A;OICI;FA;;;$me)", aloneRights(me, folder = true))
  }

  @Test
  fun `an installer is Windows' and its administrators' too, and nobody else's`(@TempDir dir: Path) {
    assertEquals("O:${me}D:P(A;;FA;;;$me)(A;;FA;;;SY)(A;;FA;;;BA)", aloneRights(me, folder = false, admins = true))
    val file = Files.createFile(dir.resolve("setup.exe.part"))
    keepForOwner(file, OwnKind.FILE, Disk(me), admins = true)
    assertThrows<IOException> { keepForOwner(file, OwnKind.FILE, Disk(me) { "$it(A;;FR;;;WD)" }, admins = true) }
    // For everything else of j3 the administrators are others.
    assertThrows<IOException> { keepForOwner(file, OwnKind.FILE, Disk(me) { aloneRights(me, false, admins = true) }) }
  }

  @Test
  fun `a new file for its owner is that where the disk knows owners`(@TempDir dir: Path) {
    val file = dir.resolve("new")
    newFileForOwner(file)
    assertTrue(Files.isRegularFile(file))
    if (j3.agents.ON_WINDOWS) assertAlone(file) else assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
    assertThrows<FileAlreadyExistsException> { newFileForOwner(file) }
  }

  @Test
  fun `it is closed from its first moment, and what the disk holds then is compared`(@TempDir dir: Path) {
    val disk = Disk(me)
    makeForOwner(dir.resolve("run"), folder = true, disk)
    assertEquals(listOf(aloneRights(me, true), aloneRights(me, true)), disk.given)
    makeForOwner(dir.resolve("file"), folder = false, Disk(me))
    // How a list came to be is no difference.
    keepForOwner(dir.resolve("run"), OwnKind.FOLDER, Disk(me) { it.replace("D:P(", "D:PAI(") })
    keepForOwner(dir.resolve("run"), OwnKind.FOLDER, Disk(me) { it.replace("D:P(", "D:PARAI(") })
  }

  @Test
  fun `another entry, another owner, a list open to the folder above and no list are refused`(@TempDir dir: Path) {
    val path = Files.createFile(dir.resolve("file"))
    for (has in listOf<(String) -> String>(
      { "$it(A;;FR;;;WD)" },
      { it.replace("O:$me", "O:S-1-5-21-1-2-3-1002") },
      { it.replace("D:P(", "D:(") },
      { it.replace("D:P(", "D:AI(") },
      { "O:${me}D:NO_ACCESS_CONTROL" },
      { "" },
    )) {
      assertThrows<IOException> { keepForOwner(path, OwnKind.FILE, Disk(me, has)) }
    }
  }

  @Test
  fun `what could not be closed is not left behind`(@TempDir dir: Path) {
    val path = dir.resolve("file")
    assertThrows<IOException> { makeForOwner(path, folder = false, Disk(me) { "O:${me}D:NO_ACCESS_CONTROL" }) }
    assertFalse(Files.exists(path))
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  fun `elsewhere the permissions are those of before`(@TempDir dir: Path) {
    makeForOwner(dir.resolve("run"), folder = true)
    makeForOwner(dir.resolve("file"), folder = false)
    assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.resolve("run"))))
    assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.resolve("file"))))
    for (name in listOf("run", "file")) Files.setPosixFilePermissions(dir.resolve(name), PosixFilePermissions.fromString("rwxr-xr-x"))
    keepForOwner(dir.resolve("run"), OwnKind.FOLDER)
    keepForOwner(dir.resolve("file"), OwnKind.FILE)
    assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.resolve("run"))))
    assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.resolve("file"))))
    assertThrows<FileAlreadyExistsException> { makeForOwner(dir.resolve("run"), folder = true) }
    assertThrows<FileAlreadyExistsException> { makeForOwner(dir.resolve("file"), folder = false) }
  }

  private fun user(path: Path) = path.fileSystem.userPrincipalLookupService.lookupPrincipalByName(System.getProperty("user.name"))

  /**
   * What Java reads of the list of [path]: one entry, the user, with everything. The user owns what j3 [closed] itself;
   * what an administrator makes in a closed folder belongs to the group of them, and its list is the same.
   */
  private fun assertAlone(path: Path, closed: Boolean = true) {
    val view = Files.getFileAttributeView(path, AclFileAttributeView::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
    val entry = view.acl.single()
    assertEquals(user(path), entry.principal())
    if (closed) assertEquals(user(path), view.owner)
    assertEquals(AclEntryPermission.entries.toSet(), entry.permissions())
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `on Windows a new folder, a new file and what is made in the folder are the user's alone`(@TempDir dir: Path) {
    val run = dir.resolve("a run")
    makeForOwner(run, folder = true)
    assertAlone(run)
    assertAlone(Files.writeString(run.resolve("made later"), "x"), closed = false)
    val file = dir.resolve("file")
    makeForOwner(file, folder = false)
    assertAlone(file)
    Files.writeString(file, "kept")
    assertEquals("kept", Files.readString(file))
    assertThrows<FileAlreadyExistsException> { makeForOwner(run, folder = true) }
    assertThrows<FileAlreadyExistsException> { makeForOwner(file, folder = false) }
    assertEquals("kept", Files.readString(file))
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `on Windows an installer that is held open is closed to other users, not to the administrators`(@TempDir dir: Path) {
    val file = dir.resolve("setup.exe.part")
    java.nio.channels.FileChannel.open(file, setOf(java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE, com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE)).use {
      keepForOwner(file, OwnKind.FILE, WindowsOwnerDisk, admins = true)
      assertEquals(3, Files.getFileAttributeView(file, AclFileAttributeView::class.java).acl.size)
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `on Windows an open folder and an open file are closed`(@TempDir dir: Path) {
    val folder = Files.createDirectory(dir.resolve("open"))
    val file = Files.writeString(dir.resolve("open.txt"), "x")
    // Everybody may read it.
    val everybody = dir.fileSystem.userPrincipalLookupService.lookupPrincipalByName("Everyone")
    for (path in listOf(folder, file)) {
      val view = Files.getFileAttributeView(path, AclFileAttributeView::class.java)
      view.acl = view.acl + java.nio.file.attribute.AclEntry.newBuilder().setType(java.nio.file.attribute.AclEntryType.ALLOW)
        .setPrincipal(everybody).setPermissions(AclEntryPermission.READ_DATA).build()
    }
    keepForOwner(folder, OwnKind.FOLDER)
    keepForOwner(file, OwnKind.FILE)
    assertAlone(folder)
    assertAlone(file)
    assertThrows<IOException> { keepForOwner(file, OwnKind.FOLDER) }
    assertThrows<IOException> { keepForOwner(folder, OwnKind.FILE) }
    assertThrows<IOException> { keepForOwner(dir.resolve("none"), OwnKind.FILE) }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `on Windows the user's own file is closed also where the list gives the user no right to change owners`(@TempDir dir: Path) {
    val file = Files.writeString(dir.resolve("models.json"), "x")
    val folder = Files.createDirectory(dir.resolve("run"))
    for (path in listOf(file, folder)) {
      val view = Files.getFileAttributeView(path, AclFileAttributeView::class.java)
      view.owner = user(path)
      // What a folder outside of the profile gives its users: "Modify".
      view.acl = listOf(java.nio.file.attribute.AclEntry.newBuilder().setType(java.nio.file.attribute.AclEntryType.ALLOW).setPrincipal(user(path))
        .setPermissions(AclEntryPermission.entries.toSet() - setOf(AclEntryPermission.WRITE_ACL, AclEntryPermission.WRITE_OWNER, AclEntryPermission.DELETE_CHILD)).build())
      keepForOwner(path, if (path == file) OwnKind.FILE else OwnKind.FOLDER)
      assertAlone(path)
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `on Windows a junction is not closed in place of a folder, and a socket is one`(@TempDir dir: Path) {
    val real = Files.createDirectory(dir.resolve("real"))
    val junction = dir.resolve("junction")
    assertEquals(0, ProcessBuilder("cmd", "/d", "/c", "mklink", "/J", "$junction", "$real").redirectErrorStream(true).start().also { it.inputStream.readAllBytes() }.waitFor())
    assertThrows<IOException> { keepForOwner(junction, OwnKind.FOLDER) }
    Files.delete(junction)
    val socket = dir.resolve("s.sock")
    ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { server ->
      server.bind(UnixDomainSocketAddress.of(socket))
      keepForOwner(socket, OwnKind.SOCKET)
      assertAlone(socket)
      assertThrows<IOException> { keepForOwner(socket, OwnKind.FILE) }
    }
    assertThrows<IOException> { keepForOwner(Files.createFile(dir.resolve("plain")), OwnKind.SOCKET) }
    assertTrue(Files.exists(real))
  }
}
