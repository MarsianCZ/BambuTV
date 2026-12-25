package cz.marsian.bambutv.presentation

import cz.marsian.bambutv.data.printer.MqttPhase
import cz.marsian.bambutv.data.printer.MqttSessionState
import cz.marsian.bambutv.data.printer.PrinterHealth
import cz.marsian.bambutv.data.printer.PrinterTelemetryReducer
import cz.marsian.bambutv.data.printer.SimulatorScenario
import cz.marsian.bambutv.data.printer.TelemetrySource
import cz.marsian.bambutv.data.printer.snapshot
import cz.marsian.bambutv.data.session.TelemetrySourceMode
import cz.marsian.bambutv.data.session.PrinterSessionOwnerState
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class DashboardStateTest {
    @Test
    fun healthAlertsRequireFreshReportsAndClearIndependentlyOfJobStatus() {
        val alert = SimulatorScenario.ERROR.snapshot(reducer, 20_000, 0).dashboard(now)
        assertEquals("Intervention required · Abnormal heatbed temperature", alert.alert)
        assertTrue(alert.healthDetails.any { it.contains("HMS_0700_0000_0003_0007") })
        assertTrue(alert.healthDetails.any { it.contains("0700_8003") })
        val stale = SimulatorScenario.STALE.snapshot(reducer, 20_000, 0).dashboard(now)
        assertNull(stale.alert)
        assertTrue(stale.healthDetails.all { it.endsWith("stale") })
        val missing = SimulatorScenario.MISSING.snapshot(reducer, 20_000, 0).dashboard(now)
        assertNull(missing.alert)
        assertTrue(missing.healthDetails.all { it.endsWith("unavailable") })
        val cleared = SimulatorScenario.HEALTH_CLEARING.snapshot(reducer, 20_000, 8).dashboard(now)
        assertNull(cleared.alert)
        assertTrue(cleared.healthDetails.all { it.endsWith("none reported") })

        val priorConnection = SimulatorScenario.ERROR.snapshot(reducer, 20_000, 0).copy(
            source = TelemetrySource.LIVE_PRINTER, phase = MqttPhase.LIVE,
            connectionStartedAtMillis = 20_001, clockMillis = 20_002,
        )
        assertNull(priorConnection.dashboard(now).alert)
        assertTrue(priorConnection.dashboard(now).healthDetails.all { it.endsWith("stale") })
        val failedWithoutCodes = SimulatorScenario.ERROR.snapshot(reducer, 20_000, 0).let {
            it.copy(telemetry = it.telemetry.copy(health = PrinterHealth()))
        }
        assertEquals("Print failed", failedWithoutCodes.dashboard(now).alert)
    }

    @Test
    fun dashboardUsesFreshKnownPhaseWithFallbackAndDisplaysSpeedSeparately() {
        assertEquals("Heating", SimulatorScenario.JOB_TRANSITION.snapshot(reducer, 20_000, 3).dashboard(now).printer)
        assertEquals("Calibrating", SimulatorScenario.JOB_TRANSITION.snapshot(reducer, 20_000, 4).dashboard(now).printer)
        assertEquals("Changing filament", SimulatorScenario.JOB_TRANSITION.snapshot(reducer, 20_000, 5).dashboard(now).printer)
        val printing = SimulatorScenario.PRINTING.snapshot(reducer, 20_000, 6).dashboard(now)
        assertEquals("Printing", printing.printer)
        assertEquals("Sport · 124%", printing.speed)
        val unknown = SimulatorScenario.UNKNOWN.snapshot(reducer, 20_000, 0).dashboard(now)
        assertEquals("Unknown state", unknown.printer)
        assertTrue(unknown.operationalDetails.any { it.endsWith("Unknown stage 987") })
    }
    private val reducer = PrinterTelemetryReducer()
    private val now = Instant.parse("2026-12-23T12:00:00Z")

    @Test
    fun compactStatusKeepsPrinterStateAndReportsFreshStaleAndUnavailableReadings() {
        fun status(scenario: SimulatorScenario) =
            scenario.snapshot(reducer, 20_000, 0).dashboard(now).pictureInPictureStatus()

        assertEquals(PictureInPictureStatus("Printing", "42%", "1h 14m", false), status(SimulatorScenario.PRINTING))
        assertEquals(PictureInPictureStatus("Paused", "42%", "1h 14m", false), status(SimulatorScenario.PAUSED))
        assertEquals(PictureInPictureStatus("Printing (stale)", "42% (stale)", "1h 14m (stale)", false),
            status(SimulatorScenario.STALE))
        assertEquals(PictureInPictureStatus("Printing", "Unavailable", "Unavailable", false),
            status(SimulatorScenario.MISSING))
        assertEquals(PictureInPictureStatus("Unavailable", "Unavailable", "Unavailable", false),
            MqttSessionState().dashboard(now).pictureInPictureStatus())
        assertEquals(PictureInPictureStatus("Printer error", "42%", "Unavailable", true), status(SimulatorScenario.ERROR))
        assertEquals(PictureInPictureStatus("Paused", "Unavailable", "Unavailable", true),
            status(SimulatorScenario.HEALTH_CLEARING))
    }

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
        assertTrue(display.jobName.startsWith("Modular storage organizer"))
        assertEquals(listOf("40 °C / 0 °C", "218 °C / 220 °C"), display.nozzles.map { it.values })
        assertEquals("60 °C / 65 °C", display.bed.values)
        assertEquals("0.6 mm", display.nozzles[1].diameter)
        assertEquals("Not detected", display.ams.single().trays[2].material)
        val active = display.ams.single().trays.single { it.active }
        assertEquals("PLA", active.material)
        assertEquals(Integer.valueOf(0xEFC570), active.rgb)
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
        assertFalse(stale.ams.single().trays.any { it.active })
        assertTrue(stale.ams.single().trays.first().colorStale)
        assertEquals("218 °C · stale / 220 °C · stale", stale.nozzles[1].values)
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

    @Test
    fun singleNozzleDoesNotImplyAmsAndOldConfigurationCannotSupplyDetails() {
        val paused = SimulatorScenario.PAUSED.snapshot(reducer, 20_000, 0).dashboard(now)
        assertEquals("208 °C / 210 °C", paused.unassignedNozzle?.values)
        assertTrue(paused.nozzles.isEmpty())
        assertTrue(paused.ams.isEmpty())
        val report = SimulatorScenario.PRINTING.snapshot(reducer, 20_000, 0)
            .copy(source = TelemetrySource.LIVE_PRINTER, configurationRevision = 1)
        val owner = PrinterSessionOwnerState(sourceMode = TelemetrySourceMode.LIVE, configurationRevision = 2)
        val display = report.forOwner(owner).dashboard(now)
        assertEquals("—", display.jobName)
        assertTrue(display.ams.isEmpty())
        assertTrue(display.nozzles.isEmpty())
    }
}
