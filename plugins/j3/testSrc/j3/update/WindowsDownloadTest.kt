package j3.update

import com.sun.jna.Pointer
import com.sun.jna.WString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class WindowsDownloadTest {
  @TempDir lateinit var folder: Path
  private val asset = Asset("j3.exe", 3, "", null)

  // Simulate Windows NIO returning null. Use the host's real disk identity for the second lookup.
  private fun key(path: Path) = downloadKey(path, null, true, ::fileKeyOf)

  @Test fun installerGetsTheFirstFreeNameWhenJavaGivesNoKey() {
    val part = Files.writeString(folder.resolve("j3-0.1.6.exe.part"), "new")
    val existing = Files.writeString(folder.resolve("j3-0.1.6.exe"), "old")
    val target = folder.resolve("j3-0.1.6 (2).exe")
    OwnFile.open(part, ::key).use { own ->
      assertEquals(target, placeFile(part, asset, "0.1.6", own))
      assertTrue(own!!.isAt(target))
    }
    assertFalse(Files.exists(part))
    assertEquals("new", Files.readString(target))
    assertEquals("old", Files.readString(existing))
  }

  @Test fun anotherFileWithTheSameNameAndBytesIsNeverPlacedOrDeleted() {
    val part = Files.writeString(folder.resolve("j3.exe.part"), "new")
    holdFile(part, ::key).use { own ->
      Files.move(part, folder.resolve("original"))
      Files.writeString(part, "new")
      assertFalse(own.isAt(part))
      assertNull(placeFile(part, asset, "0.1.6", own))
      deleteIfOurs(part, own)
      assertTrue(Files.exists(part))
    }
  }

  @Test fun aMissingIdentityNeverAuthorizesPlacementOrCleanup() {
    val part = Files.writeString(folder.resolve("j3.exe.part"), "new")
    val own = OwnFile.open(part) { downloadKey(it, null, true) { null } }
    assertNull(own)
    assertNull(placeFile(part, asset, "0.1.6", own))
    deleteIfOurs(part, own)
    assertTrue(Files.exists(part))
  }

  @Test fun cleanupUsesTheHeldIdentityAndStopsAfterClose() {
    val part = Files.writeString(folder.resolve("j3.exe.part"), "new")
    val own = holdFile(part, ::key)
    own.close()
    deleteIfOurs(part, own)
    assertTrue(Files.exists(part))
    holdFile(part, ::key).use { deleteIfOurs(part, it) }
    assertFalse(Files.exists(part))
  }

  @Test fun useNativeIdentityOnlyOnWindowsWithoutAJavaKey() {
    assertEquals("key", downloadKey(folder, "key", true) { error("unused") })
    assertNull(downloadKey(folder, null, false) { error("unused") })
  }

  @Test fun unsupportedLookupNeverAuthorizesPlacementOrCleanup() {
    val part = Files.writeString(folder.resolve("j3.exe.part"), "new")
    assertNull(OwnFile.open(part) { throw UnsupportedOperationException() })
    var supported = true
    holdFile(part) { if (supported) key(it) else throw UnsupportedOperationException() }.use { own ->
      supported = false
      assertFalse(own.isAt(part))
      deleteIfOurs(part, own)
      assertTrue(Files.exists(part))
    }
  }

  @Test fun readsTheVolumeAndBothHalvesOfTheId() {
    val api = FileApi()
    assertEquals(WindowsFileKey(11, 22, 33), readWindowsFileKey(api, api.path))
    assertEquals(1, api.closed)
  }

  @Test fun rejectsLinksDirectoriesAndMissingIdsAndReleasesEveryValidHandle() {
    for (api in listOf(FileApi(attributes = 0x400), FileApi(attributes = 0x10), FileApi(fail = 9), FileApi(fail = 18), FileApi(empty = true))) {
      assertNull(readWindowsFileKey(api, api.path))
      assertEquals(1, api.closed)
    }
    val invalid = FileApi(handle = Pointer.createConstant(-1L))
    assertNull(readWindowsFileKey(invalid, invalid.path))
    assertEquals(0, invalid.closed)
  }

  private class FileApi(
    val attributes: Int = 0x80,
    val fail: Int = -1,
    val empty: Boolean = false,
    val handle: Pointer = Pointer.createConstant(42L),
  ) : WindowsFileApi {
    val path = "C:\\Завантаження\\j3.exe.part"
    var closed = 0

    override fun CreateFileW(name: WString, access: Int, share: Int, security: Pointer?, creation: Int, flags: Int, template: Pointer?): Pointer {
      assertEquals(path, name.toString())
      assertEquals(listOf(0x80, 7, 3, 0x00200000), listOf(access, share, creation, flags))
      return handle
    }

    override fun GetFileInformationByHandleEx(handle: Pointer, kind: Int, info: Pointer, size: Int): Int {
      assertEquals(this.handle, handle)
      if (kind == fail) return 0
      when (kind) {
        9 -> {
          assertEquals(8, size)
          info.setInt(0, attributes)
        }
        18 -> {
          assertEquals(24, size)
          info.setLong(0, 11)
          info.setLong(8, if (empty) 0 else 22)
          info.setLong(16, if (empty) 0 else 33)
        }
        else -> error("Unexpected information class $kind")
      }
      return 1
    }

    override fun CloseHandle(handle: Pointer): Int {
      assertEquals(this.handle, handle)
      closed++
      return 1
    }
  }
}
