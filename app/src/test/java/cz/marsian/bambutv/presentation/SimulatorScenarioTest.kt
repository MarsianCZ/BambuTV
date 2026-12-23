package cz.marsian.bambutv.presentation

import cz.marsian.bambutv.data.camera.CameraSessionState
import cz.marsian.bambutv.data.printer.MqttPhase
import cz.marsian.bambutv.data.printer.PrinterTelemetryReducer
import cz.marsian.bambutv.data.printer.SimulatorScenario
import cz.marsian.bambutv.data.printer.snapshot
import cz.marsian.bambutv.data.session.PrinterSessionOwnerState
import cz.marsian.bambutv.data.session.TelemetrySourceMode
import cz.marsian.bambutv.presentation.camera.cameraStatus
import org.junit.Assert.*
import org.junit.Test

class SimulatorScenarioTest {
    @Test
    fun fixturesAreDeterministicAndFailuresAreIndependent() {
        val reducer = PrinterTelemetryReducer()
        for (scenario in SimulatorScenario.entries) {
            val state = scenario.snapshot(reducer, 20_000, 0)
            assertTrue(state.simulated)
            assertEquals(state, scenario.snapshot(reducer, 20_000, 0))
            val camera = cameraStatus(CameraSessionState(), PrinterSessionOwnerState(
                sourceMode = TelemetrySourceMode.SIMULATED, foreground = true,
                mqttDesired = true, simulatorScenario = scenario,
            ))
            when (scenario) {
                SimulatorScenario.MQTT_FAILURE -> {
                    assertEquals(MqttPhase.FAILED, state.phase)
                    assertFalse(state.telemetry.hasValues)
                    assertEquals("Synthetic camera preview", camera)
                }
                SimulatorScenario.CAMERA_UNAVAILABLE, SimulatorScenario.CAMERA_INTERRUPTED -> {
                    assertEquals(MqttPhase.SIMULATED, state.phase)
                    assertTrue(state.telemetry.hasValues)
                    assertTrue(camera.startsWith("Simulated camera"))
                }
                else -> assertTrue(state.telemetry.hasValues)
            }
        }
        val printing = SimulatorScenario.PRINTING
        assertTrue(printing.snapshot(reducer, 20_000, 10).telemetry.job.progressPercent!! >
            printing.snapshot(reducer, 20_000, 0).telemetry.job.progressPercent!!)
    }
}
