package j3.run

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** What a command on Windows has in its environment: the user's own, and nothing of the guard's. */
class GiveBackTest {
  @Test
  fun `the command gets back what was put aside, and nothing of the guard`() {
    val env = HashMap(mapOf("PATH" to "C:\\bin", "JAVA_TOOL_OPTIONS" to "", "_JAVA_OPTIONS" to "", "JDK_JAVA_OPTIONS" to "", "Java_Tool_Options" to "", "J3_KEPT_N" to "2",
                            "J3_KEPT_1" to "JAVA_TOOL_OPTIONS=-Da=b=c", "J3_KEPT_2" to "_JAVA_OPTIONS=-Xmx2g",
                            "J3_RUN_FOLDER" to "C:/w", "J3_RUN_INODE" to "1:2:3", "J3_RUN_FILE" to "C:/f"))
    Guard.giveBack(env)
    assertEquals(mapOf("PATH" to "C:\\bin", "JAVA_TOOL_OPTIONS" to "-Da=b=c", "_JAVA_OPTIONS" to "-Xmx2g"), env)
  }
}
