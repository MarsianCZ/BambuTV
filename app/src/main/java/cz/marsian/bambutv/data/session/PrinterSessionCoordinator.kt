package cz.marsian.bambutv.data.session

import cz.marsian.bambutv.data.camera.CameraPhase
import cz.marsian.bambutv.data.camera.CameraSession
import cz.marsian.bambutv.data.printer.MqttPhase
import cz.marsian.bambutv.data.printer.MqttSessionState
import cz.marsian.bambutv.data.printer.PrinterMqttChannel
import cz.marsian.bambutv.data.printer.SimulatorScenario
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal data class PrinterConfiguration(
    val host: String,
    val serial: String,
    val accessCode: String,
) {
    override fun toString(): String = "PrinterConfiguration(host=$host, serial=$serial, accessCode=<redacted>)"
}

internal enum class TelemetrySourceMode { NONE, LIVE, SIMULATED }

internal data class PrinterSessionOwnerState(
    val sourceMode: TelemetrySourceMode = TelemetrySourceMode.NONE,
    val foreground: Boolean = false,
    val cameraDesired: Boolean = false,
    val mqttDesired: Boolean = false,
    val hasConfiguration: Boolean = false,
    val generation: Long = 0,
    val simulatorScenario: SimulatorScenario = SimulatorScenario.PRINTING,
)

/** Owns user intent and foreground lifetime; transports remain in their independent adapters. */
internal class PrinterSessionCoordinator(
    private val mqtt: PrinterMqttChannel,
    private val camera: CameraSession,
) : AutoCloseable {
    private val mutableState = MutableStateFlow(PrinterSessionOwnerState())
    val state: StateFlow<PrinterSessionOwnerState> = mutableState.asStateFlow()
    val mqttState: StateFlow<MqttSessionState> get() = mqtt.state
    val cameraState get() = camera.state

    private var configuration: PrinterConfiguration? = null
    private var closed = false

    fun connectBoth(nextConfiguration: PrinterConfiguration) {
        checkOpen()
        if (configuration != nextConfiguration) stopChannels(clearConfiguration = false)
        configuration = nextConfiguration
        val nextGeneration = mutableState.value.generation + 1
        mutableState.value = mutableState.value.copy(
            sourceMode = TelemetrySourceMode.LIVE,
            cameraDesired = true,
            mqttDesired = true,
            hasConfiguration = true,
            generation = nextGeneration,
        )
        if (mutableState.value.foreground) {
            mqtt.connect(nextConfiguration)
            camera.connect(nextConfiguration)
        }
    }

    fun retryMqtt() {
        checkOpen()
        val current = mutableState.value
        if (current.sourceMode == TelemetrySourceMode.SIMULATED) {
            mutableState.value = current.copy(mqttDesired = true, generation = current.generation + 1)
            if (current.foreground) mqtt.startSimulator(current.simulatorScenario)
            return
        }
        val config = configuration ?: return
        mutableState.value = current.copy(
            sourceMode = TelemetrySourceMode.LIVE,
            mqttDesired = true,
            hasConfiguration = true,
            generation = current.generation + 1,
        )
        if (current.foreground) mqtt.connect(config)
    }

    fun retryCamera() {
        checkOpen()
        if (mutableState.value.sourceMode == TelemetrySourceMode.SIMULATED) return
        val config = configuration ?: return
        val current = mutableState.value
        mutableState.value = current.copy(
            sourceMode = TelemetrySourceMode.LIVE,
            cameraDesired = true,
            hasConfiguration = true,
            generation = current.generation + 1,
        )
        if (current.foreground) camera.connect(config)
    }

    fun stopMqtt() {
        if (closed) return
        val next = mutableState.value.copy(mqttDesired = false, generation = mutableState.value.generation + 1)
        if (!next.cameraDesired) configuration = null
        mutableState.value = next.copy(hasConfiguration = configuration != null)
        mqtt.disconnect()
    }

    fun stopCamera() {
        if (closed) return
        val next = mutableState.value.copy(cameraDesired = false, generation = mutableState.value.generation + 1)
        if (!next.mqttDesired) configuration = null
        mutableState.value = next.copy(hasConfiguration = configuration != null)
        camera.disconnect()
    }

    fun stopAll() {
        if (closed) return
        stopChannels(clearConfiguration = true)
    }

    fun startSimulator(scenario: SimulatorScenario = mutableState.value.simulatorScenario) {
        checkOpen()
        // A simulated telemetry source is kept separate from a real printer camera session.
        camera.disconnect()
        configuration = null
        val current = mutableState.value
        mutableState.value = current.copy(
            sourceMode = TelemetrySourceMode.SIMULATED,
            simulatorScenario = scenario,
            cameraDesired = false,
            mqttDesired = true,
            hasConfiguration = false,
            generation = current.generation + 1,
        )
        mqtt.disconnect()
        if (current.foreground) mqtt.startSimulator(scenario)
    }

    fun stopSimulator() {
        if (closed) return
        mutableState.value = mutableState.value.copy(mqttDesired = false, generation = mutableState.value.generation + 1)
        mqtt.disconnect()
    }

    fun onForeground() {
        if (closed || mutableState.value.foreground) return
        val current = mutableState.value
        mutableState.value = current.copy(foreground = true)
        val config = configuration
        if (current.mqttDesired) {
            if (current.sourceMode == TelemetrySourceMode.SIMULATED) mqtt.startSimulator(current.simulatorScenario)
            else if (config != null && mqtt.state.value.phase != MqttPhase.FAILED) mqtt.connect(config)
        } else if (!current.mqttDesired) {
            mqtt.disconnect()
        }
        val cameraRequiresManualRetry = camera.state.value.phase in setOf(CameraPhase.FAILED, CameraPhase.INTERRUPTED)
        if (current.cameraDesired && current.sourceMode == TelemetrySourceMode.LIVE && config != null && !cameraRequiresManualRetry) {
            camera.connect(config)
        } else if (!current.cameraDesired) {
            camera.disconnect()
        }
    }

    fun onBackground() {
        if (closed || !mutableState.value.foreground) return
        mutableState.value = mutableState.value.copy(foreground = false)
        mqtt.suspendConnection()
        camera.suspendPlayback()
    }

    private fun stopChannels(clearConfiguration: Boolean) {
        mqtt.disconnect()
        camera.disconnect()
        if (clearConfiguration) configuration = null
        val current = mutableState.value
        mutableState.value = current.copy(
            cameraDesired = false,
            mqttDesired = false,
            hasConfiguration = !clearConfiguration && configuration != null,
            generation = current.generation + 1,
        )
    }

    private fun checkOpen() = check(!closed) { "Printer session coordinator is closed." }

    override fun close() {
        if (closed) return
        stopChannels(clearConfiguration = true)
        closed = true
        mqtt.close()
        camera.close()
    }
}
