package cz.marsian.bambutv

import cz.marsian.bambutv.data.session.MonitoringSessionUsage
import org.junit.Assert.*
import org.junit.Test

class FloatingMonitorStateTest {
    @Test
    fun startsDisabledAndRequiresTheCurrentExplicitRequestAndPermission() {
        val monitor = FloatingMonitorState()
        assertNull(monitor.status.value.request)
        assertFalse(monitor.confirmStart(1, allowed = true))

        val denied = monitor.requestStart()
        assertFalse(monitor.confirmStart(denied, allowed = false))
        assertFalse(monitor.status.value.running)
        assertNotNull(monitor.status.value.error)
        assertFalse(monitor.confirmStart(denied, allowed = true))

        val allowed = monitor.requestStart()
        assertTrue(monitor.confirmStart(allowed, allowed = true))
        assertTrue(monitor.status.value.running)
        assertNull(monitor.status.value.error)
    }

    @Test
    fun cancelAndRevocationInvalidateDelayedStartsAndOldTeardown() {
        val monitor = FloatingMonitorState()
        val cancelled = monitor.requestStart()
        assertTrue(monitor.finish(cancelled))
        assertFalse(monitor.confirmStart(cancelled, allowed = true))

        val active = monitor.requestStart()
        assertTrue(monitor.confirmStart(active, allowed = true))
        assertFalse(monitor.finish(cancelled))
        assertTrue(monitor.finish(active, "Permission revoked"))
        assertFalse(monitor.status.value.running)
        assertEquals("Permission revoked", monitor.status.value.error)
        assertFalse(monitor.confirmStart(active, allowed = true))
    }

    @Test
    fun dashboardAndOverlayKeepOneSessionUntilTheLastOwnerLeaves() {
        val events = mutableListOf<String>()
        val usage = MonitoringSessionUsage({ events += "resume" }, { events += "suspend" })
        val activity = Any()
        val monitor = Any()

        usage.acquire(activity)
        usage.acquire(monitor)
        usage.release(activity)
        usage.acquire(activity)
        usage.release(monitor)
        assertEquals(listOf("resume"), events)
        usage.release(activity)
        usage.release(monitor)
        assertEquals(listOf("resume", "suspend"), events)

        usage.acquire(activity)
        usage.acquire(activity)
        usage.acquire(monitor)
        usage.release(activity)
        usage.release(monitor)
        assertEquals(listOf("resume", "suspend", "resume", "suspend"), events)
    }
}
