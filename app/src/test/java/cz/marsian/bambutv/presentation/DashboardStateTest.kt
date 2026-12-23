package cz.marsian.bambutv.presentation

import cz.marsian.bambutv.data.printer.MqttPhase
import cz.marsian.bambutv.data.printer.MqttSessionState
import cz.marsian.bambutv.data.printer.PrinterTelemetryReducer
import cz.marsian.bambutv.data.printer.SimulatorScenario
import cz.marsian.bambutv.data.printer.TelemetrySource
import cz.marsian.bambutv.data.printer.snapshot
import cz.marsian.bambutv.data.session.TelemetrySourceMode
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class DashboardStateTest {
    private val reducer = PrinterTelemetryReducer()
    private val now = Instant.parse("2026-12-23T12:00:00Z")

    @Test
    fun freshPrintingShowsCompletionAnchoredToRemainingObservation() {
        val fixture = SimulatorScenario.PRINTING.snapshot(reducer, 20_000, 0)
        val live = fixture.copy(source = TelemetrySource.LIVE_PRINTER, phase = MqttPhase.LIVE,
            connectionStartedAtMillis = 19_000, clockMillis = 22_000)
        val display = live.dashboard(now)
        assertEquals("Printing", display.printer)
        assertEquals("42%", display.progress)
        assertEquals("1h 14m", display.remaining)
        assertEquals("118 / 200", display.layers)
        assertEquals("218.5 °C", display.nozzle)
        assertEquals("60 °C", display.bed)
        assertEquals("2 modules", display.ams)
        assertEquals(now.plusSeconds(74 * 60L - 2), display.completion)
        assertNull(live.copy(clockMillis = 31_000).dashboard(now).completion)
        assertNull(live.copy(connectionStartedAtMillis = 21_000).dashboard(now).completion)
    }

    @Test
    fun missingStaleAndStoppedReadingsStayDistinct() {
        val missing = SimulatorScenario.MISSING.snapshot(reducer, 20_000, 0).dashboard(now)
        assertEquals("—", missing.progress)
        assertEquals("118 / —", missing.layers)
        val stale = SimulatorScenario.STALE.snapshot(reducer, 20_000, 0).dashboard(now)
        assertEquals("42% · stale", stale.progress)
        assertFalse(stale.progressFresh)
        assertEquals("118 · stale / 200 · stale", stale.layers)
        assertNull(stale.completion)
        val stopped = SimulatorScenario.PRINTING.snapshot(reducer, 20_000, 0).copy(phase = MqttPhase.DISCONNECTED)
        assertTrue(stopped.forMode(TelemetrySourceMode.SIMULATED).simulated)
        assertEquals("42% · stale", stopped.dashboard(now).progress)
        assertEquals(MqttSessionState(), stopped.forMode(TelemetrySourceMode.LIVE))
    }

    @Test
    fun onlyRunningJobsGetCompletionAndUnknownStateIsReadable() {
        val scenarios = mapOf(
            SimulatorScenario.IDLE to "Idle",
            SimulatorScenario.PAUSED to "Paused",
            SimulatorScenario.COMPLETED to "Completed",
            SimulatorScenario.ERROR to "Printer error",
            SimulatorScenario.UNKNOWN to "Unknown state",
        )
        for ((scenario, expected) in scenarios) {
            val display = scenario.snapshot(reducer, 20_000, 0).dashboard(now)
            assertEquals(expected, display.printer)
            assertNull(display.completion)
        }
        assertEquals("—", SimulatorScenario.COMPLETED.snapshot(reducer, 20_000, 0).dashboard(now).remaining)
        val printing = SimulatorScenario.PRINTING.snapshot(reducer, 20_000, 0)
        val partial = printing.copy(telemetry = printing.telemetry.copy(job = printing.telemetry.job.copy(state = null)))
        assertEquals("1h 14m", partial.dashboard(now).remaining)
        assertNull(partial.dashboard(now).completion)
    }
}
