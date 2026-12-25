package cz.marsian.bambutv.data.session

import cz.marsian.bambutv.data.camera.CameraPhase
import cz.marsian.bambutv.data.camera.CameraSession
import cz.marsian.bambutv.data.configuration.PrinterConfiguration
import cz.marsian.bambutv.data.printer.MqttPhase
import cz.marsian.bambutv.data.printer.MqttSessionState
import cz.marsian.bambutv.data.printer.PrinterMqttChannel
import cz.marsian.bambutv.data.printer.SimulatorScenario
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal enum class TelemetrySourceMode { NONE, LIVE, SIMULATED }

internal data class PrinterSessionOwnerState(
    val sourceMode: TelemetrySourceMode = TelemetrySourceMode.NONE,
    val foreground: Boolean = false,
    val cameraDesired: Boolean = false,
    val mqttDesired: Boolean = false,
    val hasConfiguration: Boolean = false,
    val generation: Long = 0,
    val configurationRevision: Long = 0,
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
        val current = mutableState.value
        val changed = configuration != nextConfiguration
        val mqttNeedsConnection = changed || !current.mqttDesired ||
            (mqtt.state.value.configurationRevision == current.configurationRevision &&
                mqtt.state.value.phase == MqttPhase.FAILED)
        val cameraNeedsConnection = changed || !current.cameraDesired || cameraRequiresManualRetry()
        if (!mqttNeedsConnection && !cameraNeedsConnection) return
        if (changed) {
            mqtt.disconnect()
            camera.disconnect()
        }
        val revision = current.configurationRevision + if (changed) 1 else 0
        configuration = nextConfiguration
        mutableState.value = current.copy(
            sourceMode = TelemetrySourceMode.LIVE,
            cameraDesired = true,
            mqttDesired = true,
            hasConfiguration = true,
            generation = current.generation + 1,
            configurationRevision = revision,
        )
        if (mutableState.value.foreground) {
            if (mqttNeedsConnection) mqtt.connect(nextConfiguration, revision)
            if (cameraNeedsConnection) camera.connect(nextConfiguration)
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
        if (current.foreground) mqtt.connect(config, current.configurationRevision)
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
        mutableState.value = next
        mqtt.disconnect()
    }

    fun stopCamera() {
        if (closed) return
        val next = mutableState.value.copy(cameraDesired = false, generation = mutableState.value.generation + 1)
        mutableState.value = next
        camera.disconnect()
    }

    fun stopAll() {
        if (closed) return
        stopChannels(clearConfiguration = false)
    }

    fun forgetConfiguration() {
        if (closed) return
        stopChannels(clearConfiguration = true)
        val current = mutableState.value
        mutableState.value = current.copy(
            sourceMode = TelemetrySourceMode.NONE,
            configurationRevision = current.configurationRevision + 1,
        )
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
        val mqttState = mqtt.state.value
        val mqttRequiresManualRetry = mqttState.configurationRevision == current.configurationRevision &&
            mqttState.phase == MqttPhase.FAILED
        if (current.mqttDesired) {
            if (current.sourceMode == TelemetrySourceMode.SIMULATED) mqtt.startSimulator(current.simulatorScenario)
            else if (config != null && !mqttRequiresManualRetry) {
                mqtt.connect(config, current.configurationRevision)
            }
        } else {
            mqtt.disconnect()
        }
        if (current.cameraDesired && current.sourceMode == TelemetrySourceMode.LIVE && config != null && !cameraRequiresManualRetry()) {
            camera.connect(config)
        } else if (!current.cameraDesired) {
            camera.disconnect()
        }
    }

    private fun cameraRequiresManualRetry(): Boolean =
        camera.state.value.phase in setOf(CameraPhase.FAILED, CameraPhase.INTERRUPTED)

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
