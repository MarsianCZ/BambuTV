package cz.marsian.bambutv.presentation

import cz.marsian.bambutv.data.camera.CameraSessionState
import cz.marsian.bambutv.data.printer.MqttPhase
import cz.marsian.bambutv.data.printer.PrinterTelemetryReducer
import cz.marsian.bambutv.data.printer.TrayAddress
import cz.marsian.bambutv.data.printer.SimulatorScenario
import cz.marsian.bambutv.data.printer.snapshot
import cz.marsian.bambutv.data.session.PrinterSessionOwnerState
import cz.marsian.bambutv.data.session.TelemetrySourceMode
import cz.marsian.bambutv.presentation.camera.cameraStatus
import org.junit.Assert.*
import org.junit.Test

class SimulatorScenarioTest {
    @Test
    fun extendedScenariosExerciseDeltasAndTransitions() {
        val reducer = PrinterTelemetryReducer()
        val printing = SimulatorScenario.PRINTING
        val before = printing.snapshot(reducer, 20_000, 2).telemetry
        val after = printing.snapshot(reducer, 22_000, 3).telemetry
        assertNotEquals(before.temperatures.extruders[1]?.actualC, after.temperatures.extruders[1]?.actualC)
        assertEquals(before.temperatures.extruders[1]?.targetC, after.temperatures.extruders[1]?.targetC)
        val beforeSwitch = printing.snapshot(reducer, 24_000, 5).telemetry
        val switched = printing.snapshot(reducer, 26_000, 6).telemetry
        assertEquals(beforeSwitch.temperatures.extruders[1]?.actualC, switched.temperatures.extruders[1]?.actualC)
        assertNotEquals(beforeSwitch.temperatures.extruders[1]?.targetC, switched.temperatures.extruders[1]?.targetC)
        assertEquals(TrayAddress(0, 0), switched.ams.activeTray)

        val partial = SimulatorScenario.PARTIAL.snapshot(reducer, 30_000, 7)
        assertTrue(partial.isFieldLive("extruder/1/actual"))
        assertFalse(partial.isFieldLive("extruder/0/actual"))
        assertFalse(partial.isFieldLive("ams/0/tray/3/material"))
        val transition = SimulatorScenario.JOB_TRANSITION.snapshot(reducer, 26_000, 3)
        assertEquals("Calibration bracket", transition.telemetry.job.name)
        assertNull(transition.telemetry.job.progressPercent)
        assertNull(transition.telemetry.job.currentLayer)
    }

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
