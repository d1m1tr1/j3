package j3.ui

import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

class ThreadsControllerServiceTest {
  @Test
  fun `the thread list's controller is a project service`() {
    assertNotNull(ThreadsController::class.java.getAnnotation(com.intellij.openapi.components.Service::class.java))
  }
}
