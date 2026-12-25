package cz.marsian.bambutv.data.printer

import cz.marsian.bambutv.data.session.MonotonicClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SimulatorSessionTest {
    @Test
    fun sessionSchedulesDeltasAndCancelsTicksWhenReplacedStoppedOrSuspended() = runBlocking {
        val clock = MonotonicClock { 60_000L + System.nanoTime() / 1_000_000L }
        PrinterMqttSession({ error("Simulation must never initialize MQTT TLS") }, clock, 50).use { session ->
            session.startSimulator(SimulatorScenario.PARTIAL)
            val partial = withTimeout(3_000) {
                session.state.first { it.simulated && it.telemetry.hasValues &&
                    !it.isFieldLive("extruder/0/actual") && it.isFieldLive("extruder/1/actual") }
            }
            assertTrue(partial.isFieldLive("extruder/1/target"))

            session.startSimulator(SimulatorScenario.JOB_TRANSITION)
            val identity = withTimeout(3_000) {
                session.state.first { it.telemetry.job.identifiers["subtask_id"] == "8002" }
            }
            assertNull(identity.telemetry.job.state)
            assertEquals(20, identity.telemetry.job.remainingMinutes)
            val newJob = withTimeout(3_000) {
                session.state.first { it.telemetry.job.progressPercent == 3 }
            }
            assertEquals("Calibration bracket", newJob.telemetry.job.name)

            session.startSimulator(SimulatorScenario.IDLE)
            val idle = withTimeout(3_000) { session.state.first { it.telemetry.job.state == "IDLE" } }
            delay(180)
            assertEquals(idle, session.state.value)

            session.startSimulator(SimulatorScenario.HEALTH_CLEARING)
            withTimeout(3_000) { session.state.first { it.telemetry.health.hms?.isNotEmpty() == true } }
            withTimeout(3_000) { session.state.first { it.telemetry.health.hms?.isEmpty() == true } }
            session.disconnect()
            val stopped = withTimeout(3_000) { session.state.first { it.phase == MqttPhase.DISCONNECTED } }
            delay(180)
            assertEquals(stopped, session.state.value)

            session.startSimulator(SimulatorScenario.PARTIAL)
            withTimeout(3_000) { session.state.first { it.phase == MqttPhase.SIMULATED } }
            session.suspendConnection()
            val suspended = withTimeout(3_000) { session.state.first { it.phase == MqttPhase.DISCONNECTED } }
            delay(180)
            assertEquals(suspended, session.state.value)
        }
    }
}
