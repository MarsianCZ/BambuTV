package cz.marsian.bambutv.presentation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitoringWindowPolicyTest {
    @Test
    fun `TV PiP requires Android 14 and the system feature`() {
        assertFalse(MonitoringWindowPolicy.supportsPip(33, true))
        assertFalse(MonitoringWindowPolicy.supportsPip(34, false))
        assertTrue(MonitoringWindowPolicy.supportsPip(34, true))
        assertTrue(MonitoringWindowPolicy.supportsPip(37, true))
    }

    @Test
    fun `screen stays on only for opted-in full-screen resumed activity`() {
        for (requested in listOf(false, true)) {
            for (resumed in listOf(false, true)) {
                for (inPip in listOf(false, true)) {
                    assertEquals(
                        requested && resumed && !inPip,
                        MonitoringWindowPolicy.keepScreenOn(requested, resumed, inPip),
                    )
                }
            }
        }
    }
}
