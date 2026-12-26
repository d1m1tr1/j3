package j3.ui.web

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The servers of this computer as Linux and Windows list them. */
class ListenersTest {
  @Test
  fun `Linux names the sockets that wait for calls to this computer`() {
    val v4 = """
  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
   0: 0100007F:1435 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 41001 1 0 100 0 0 10 0
   1: 00000000:0BB8 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 41002 1 0 100 0 0 10 0
   2: 0500A8C0:1F90 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 41003 1 0 100 0 0 10 0
   3: 0100007F:1436 0100007F:9C40 01 00000000:00000000 00:00000000 00000000  1000        0 41004 1 0 100 0 0 10 0
"""
    assertEquals(mapOf(41001L to 5173, 41002L to 3000), procListeners(v4))
    val v6 = """
   0: 00000000000000000000000001000000:1435 00000000000000000000000000000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 51 1 0
   1: 0000000000000000FFFF00000100007F:1436 00000000000000000000000000000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 52 1 0
   2: 00000000000000000000000000000000:1437 00000000000000000000000000000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 53 1 0
   3: 000080FE00000000FF005450B6AD1DFE:1438 00000000000000000000000000000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 54 1 0
"""
    assertEquals(mapOf(51L to 5173, 52L to 5174, 53L to 5175), procListeners(v6))
  }

  @Test
  fun `Windows names them in the language of the system`() {
    val german = """
Aktive Verbindungen

  Proto  Lokale Adresse         Remoteadresse          Status           PID
  TCP    0.0.0.0:3000           0.0.0.0:0              ABHÖREN         4120
  TCP    127.0.0.1:5173         0.0.0.0:0              ABHÖREN         5000
  TCP    127.0.0.1:5173         127.0.0.1:60100        HERGESTELLT     5000
  TCP    192.168.0.5:139        0.0.0.0:0              ABHÖREN         4
  TCP    [::1]:5174             [::]:0                 ABHÖREN         5001
  UDP    0.0.0.0:5353           *:*                                    1200
"""
    assertEquals(setOf(4120L to 3000, 5000L to 5173, 5001L to 5174), netstatListeners(german))
  }
}
