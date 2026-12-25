package cz.marsian.bambutv.data.session

import cz.marsian.bambutv.data.configuration.PrinterConfigurationRepository
import cz.marsian.bambutv.presentation.forOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cz.marsian.bambutv.data.configuration.PrinterConfiguration
import cz.marsian.bambutv.data.camera.CameraPhase
import cz.marsian.bambutv.data.camera.CameraSession
import cz.marsian.bambutv.data.camera.CameraSessionState
import cz.marsian.bambutv.data.printer.MqttPhase
import cz.marsian.bambutv.data.printer.MqttSessionState
import cz.marsian.bambutv.data.printer.PrinterMqttChannel
import cz.marsian.bambutv.data.printer.TelemetrySource

class PrinterSessionCoordinatorTest {
    @Test
    fun foregroundBoundarySuspendsAndResumesOnlyDesiredChannels() {
        val mqtt = FakeMqtt()
        val camera = FakeCamera()
        val owner = PrinterSessionCoordinator(mqtt, camera)
        owner.onForeground()
        owner.connectBoth(configuration("TVTEST123"))

        assertEquals(1, mqtt.connectCalls)
        assertEquals(1, camera.connectCalls)
        owner.onBackground()
        owner.onBackground()
        assertEquals(1, mqtt.suspendCalls)
        assertEquals(1, camera.suspendCalls)
        assertFalse(owner.state.value.foreground)
        assertTrue(owner.state.value.cameraDesired)
        assertTrue(owner.state.value.mqttDesired)

        owner.onForeground()
        owner.onForeground()
        assertEquals(2, mqtt.connectCalls)
        assertEquals(2, camera.connectCalls)
        owner.close()
    }

    @Test
    fun explicitStopPreventsResumeAfterBackgroundTransition() {
        val mqtt = FakeMqtt()
        val camera = FakeCamera()
        val owner = PrinterSessionCoordinator(mqtt, camera)
        owner.onForeground()
        owner.connectBoth(configuration("TVTEST123"))
        owner.stopAll()
        owner.onBackground()
        owner.onForeground()

        assertEquals(1, mqtt.connectCalls)
        assertEquals(1, camera.connectCalls)
        assertFalse(owner.state.value.mqttDesired)
        assertFalse(owner.state.value.cameraDesired)
        assertEquals(MqttPhase.DISCONNECTED, mqtt.state.value.phase)
        assertEquals(null, mqtt.state.value.diagnostic)
        owner.close()
    }

    @Test
    fun cameraAndMqttRecoveryRemainIndependentAndCanBeRetriedSeparately() {
        val mqtt = FakeMqtt()
        val camera = FakeCamera()
        val owner = PrinterSessionCoordinator(mqtt, camera)
        owner.onForeground()
        owner.connectBoth(configuration("TVTEST123"))

        mqtt.setState(MqttSessionState(phase = MqttPhase.RECONNECTING, source = TelemetrySource.LIVE_PRINTER, configurationRevision = owner.state.value.configurationRevision))
        camera.setState(CameraSessionState(phase = CameraPhase.PLAYING))
        owner.retryMqtt()
        assertEquals(2, mqtt.connectCalls)
        assertEquals(1, camera.connectCalls)
        assertEquals(CameraPhase.PLAYING, camera.state.value.phase)
        mqtt.setState(mqtt.state.value.copy(phase = MqttPhase.LIVE))
        camera.setState(CameraSessionState(phase = CameraPhase.RECONNECTING))
        owner.retryCamera()
        assertEquals(MqttPhase.LIVE, mqtt.state.value.phase)
        assertEquals(2, mqtt.connectCalls)
        assertEquals(2, camera.connectCalls)
        assertTrue(owner.state.value.mqttDesired)
        assertTrue(owner.state.value.cameraDesired)
        owner.close()
    }

    @Test
    fun terminalChannelFailuresDoNotAutoRetryAfterForegroundResume() {
        val mqtt = FakeMqtt()
        val camera = FakeCamera()
        val owner = PrinterSessionCoordinator(mqtt, camera)
        owner.onForeground()
        owner.connectBoth(configuration("TVTEST123"))
        mqtt.setState(MqttSessionState(phase = MqttPhase.FAILED, source = TelemetrySource.LIVE_PRINTER, configurationRevision = owner.state.value.configurationRevision))
        camera.setState(CameraSessionState(phase = CameraPhase.FAILED, diagnostic = "synthetic failure"))

        owner.onBackground()
        owner.onForeground()
        assertEquals(1, mqtt.connectCalls)
        assertEquals(1, camera.connectCalls)
        assertEquals(MqttPhase.FAILED, mqtt.state.value.phase)
        assertEquals(CameraPhase.FAILED, camera.state.value.phase)

        owner.retryMqtt()
        owner.retryCamera()
        assertEquals(2, mqtt.connectCalls)
        assertEquals(2, camera.connectCalls)
        owner.close()
    }

    @Test
    fun switchingPrinterStopsBothOldChannelsBeforeApplyingNewIdentity() {
        val mqtt = FakeMqtt()
        val camera = FakeCamera()
        val owner = PrinterSessionCoordinator(mqtt, camera)
        owner.onForeground()
        owner.connectBoth(configuration("TVTEST123"))
        val priorMqttDisconnects = mqtt.disconnectCalls
        val priorCameraDisconnects = camera.disconnectCalls
        val initialGeneration = owner.state.value.generation
        owner.connectBoth(configuration("TVTEST456"))

        assertEquals(priorMqttDisconnects + 1, mqtt.disconnectCalls)
        assertEquals(priorCameraDisconnects + 1, camera.disconnectCalls)
        assertEquals("TVTEST456", mqtt.configurations.last().serial)
        assertEquals("TVTEST456", camera.configurations.last().serial)
        assertTrue(owner.state.value.generation > initialGeneration)
        assertFalse(owner.state.value.toString().contains("test-secret"))
        owner.close()
    }

    @Test
    fun simulatorHasItsOwnModeStopsCameraAndRemainsDesiredAcrossForegroundChanges() {
        val mqtt = FakeMqtt()
        val camera = FakeCamera()
        val owner = PrinterSessionCoordinator(mqtt, camera)
        owner.onForeground()
        owner.connectBoth(configuration("TVTEST123"))
        val priorCameraDisconnects = camera.disconnectCalls
        owner.startSimulator()

        assertEquals(TelemetrySourceMode.SIMULATED, owner.state.value.sourceMode)
        assertFalse(owner.state.value.cameraDesired)
        assertTrue(owner.state.value.mqttDesired)
        assertFalse(owner.state.value.hasConfiguration)
        assertEquals(priorCameraDisconnects + 1, camera.disconnectCalls)
        assertEquals(1, mqtt.simulatorCalls)
        val cameraConnectCalls = camera.connectCalls
        owner.retryCamera()
        assertEquals(cameraConnectCalls, camera.connectCalls)

        owner.onBackground()
        owner.onForeground()
        assertEquals(2, mqtt.simulatorCalls)
        assertEquals(TelemetrySourceMode.SIMULATED, owner.state.value.sourceMode)
        owner.stopSimulator()
        owner.onBackground()
        owner.onForeground()
        assertEquals(2, mqtt.simulatorCalls)
        owner.close()
    }

    @Test
    fun repeatedForegroundTransitionsAndCloseAreIdempotent() {
        val mqtt = FakeMqtt()
        val camera = FakeCamera()
        val owner = PrinterSessionCoordinator(mqtt, camera)
        owner.onForeground()
        owner.onForeground()
        assertEquals(1, mqtt.disconnectCalls)
        assertEquals(1, camera.disconnectCalls)
        owner.connectBoth(configuration("TVTEST123"))
        owner.close()
        owner.close()
        assertEquals(1, mqtt.closeCalls)
        assertEquals(1, camera.closeCalls)
    }

    @Test
    fun backoffIsBoundedAndResettableAfterSubscribe() {
        val policy = RetryBackoffPolicy(listOf(10, 20, 30))
        assertEquals(10L, policy.nextDelayMillis())
        assertEquals(20L, policy.nextDelayMillis())
        assertEquals(30L, policy.nextDelayMillis())
        assertEquals(30L, policy.nextDelayMillis())
        policy.reset()
        assertEquals(10L, policy.nextDelayMillis())
        assertEquals(1, policy.attempts)
    }

    @Test
    fun startupWaitsForLoadAndConnectsOnlyOnce() = runBlocking {
        val mqtt = FakeMqtt()
        val camera = FakeCamera()
        val owner = PrinterSessionCoordinator(mqtt, camera)
        val repository = FakeConfigurationRepository(loadGate = CompletableDeferred())
        val setup = PrinterSetup(repository, owner, this)
        owner.onForeground()
        owner.onBackground()
        owner.onForeground()
        assertTrue(setup.state.value.busy)
        assertEquals(0, mqtt.connectCalls)
        assertEquals(0, camera.connectCalls)

        checkNotNull(repository.loadGate).complete(configuration("TVTEST123"))
        yield()
        assertEquals("TVTEST123", setup.state.value.saved?.serial)
        setup.connectSaved()
        owner.onForeground()
        assertEquals(1, mqtt.connectCalls)
        assertEquals(1, camera.connectCalls)

        owner.stopMqtt()
        owner.onBackground()
        owner.onForeground()
        assertEquals(1, mqtt.connectCalls)
        assertEquals(2, camera.connectCalls)
        owner.close()
    }

    @Test
    fun firstLaunchWithoutConfigurationRemainsDisconnected() = runBlocking {
        val mqtt = FakeMqtt()
        val camera = FakeCamera()
        val owner = PrinterSessionCoordinator(mqtt, camera)
        val setup = PrinterSetup(FakeConfigurationRepository(), owner, this)
        owner.onForeground()
        yield()
        assertFalse(setup.state.value.busy)
        assertEquals(null, setup.state.value.saved)
        assertEquals(0, mqtt.connectCalls)
        assertEquals(0, camera.connectCalls)
        owner.close()
    }

    @Test
    fun committedEditSuppressesObsoleteTelemetryEvenWithSameSerial() = runBlocking {
        val mqtt = FakeMqtt()
        val camera = FakeCamera()
        val owner = PrinterSessionCoordinator(mqtt, camera)
        val repository = FakeConfigurationRepository(configuration("TVTEST123"))
        val setup = PrinterSetup(repository, owner, this)
        owner.onForeground()
        yield()
        val oldReading = mqtt.state.value.copy(diagnostic = "Old diagnostic")

        repository.failWrites = true
        setup.saveAndConnect("127.0.0.2", "TVTEST123", "test-secret")
        yield()
        assertEquals("127.0.0.1", setup.state.value.saved?.host)
        assertEquals(1, mqtt.connectCalls)
        assertEquals(1, camera.connectCalls)

        repository.failWrites = false
        setup.saveAndConnect("127.0.0.2", "TVTEST123", "test-secret")
        yield()
        assertEquals("127.0.0.2", repository.saved?.host)
        assertEquals(2, mqtt.connectCalls)
        assertEquals(2, camera.connectCalls)
        assertEquals(MqttSessionState(), oldReading.forOwner(owner.state.value))

        setup.forget()
        yield()
        assertEquals(null, repository.saved)
        assertFalse(owner.state.value.hasConfiguration)
        assertEquals(MqttSessionState(), oldReading.forOwner(owner.state.value))
        owner.close()
    }

    @Test
    fun simulationSelectedDuringLoadRetainsSavedPrinterForExplicitReconnect() = runBlocking {
        val mqtt = FakeMqtt()
        val camera = FakeCamera()
        val owner = PrinterSessionCoordinator(mqtt, camera)
        val repository = FakeConfigurationRepository(loadGate = CompletableDeferred())
        val setup = PrinterSetup(repository, owner, this)
        owner.onForeground()
        owner.startSimulator()
        checkNotNull(repository.loadGate).complete(configuration("TVTEST123"))
        yield()
        assertEquals("TVTEST123", setup.state.value.saved?.serial)
        assertEquals(0, camera.connectCalls)

        owner.stopSimulator()
        owner.onBackground()
        owner.onForeground()
        assertEquals(0, mqtt.connectCalls)
        setup.connectSaved()
        assertEquals(1, mqtt.connectCalls)
        assertEquals(1, camera.connectCalls)
        assertEquals(TelemetrySourceMode.LIVE, owner.state.value.sourceMode)
        owner.close()
    }

    @Test
    fun simulationSelectedWhileSavingTakesPrecedenceOverPendingConnection() = runBlocking {
        val mqtt = FakeMqtt()
        val camera = FakeCamera()
        val owner = PrinterSessionCoordinator(mqtt, camera)
        val repository = FakeConfigurationRepository(saveGate = CompletableDeferred())
        val setup = PrinterSetup(repository, owner, this)
        owner.onForeground()
        yield()
        setup.saveAndConnect("127.0.0.1", "TVTEST123", "test-secret")
        yield()
        owner.startSimulator()
        checkNotNull(repository.saveGate).complete(Unit)
        yield()
        assertEquals("TVTEST123", setup.state.value.saved?.serial)
        assertEquals(TelemetrySourceMode.SIMULATED, owner.state.value.sourceMode)
        assertEquals(0, mqtt.connectCalls)
        assertEquals(0, camera.connectCalls)
        owner.close()
    }

    private class FakeConfigurationRepository(
        var saved: PrinterConfiguration? = null,
        val loadGate: CompletableDeferred<PrinterConfiguration?>? = null,
        val saveGate: CompletableDeferred<Unit>? = null,
    ) : PrinterConfigurationRepository {
        var failWrites = false

        override suspend fun load(): PrinterConfiguration? = loadGate?.await() ?: saved

        override suspend fun save(configuration: PrinterConfiguration) {
            saveGate?.await()
            check(!failWrites)
            saved = configuration
        }

        override suspend fun delete() {
            saved = null
        }
    }

    private fun configuration(serial: String) = PrinterConfiguration("127.0.0.1", serial, "test-secret")

    private class FakeMqtt : PrinterMqttChannel {
        private val mutableState = MutableStateFlow(MqttSessionState())
        override val state: StateFlow<MqttSessionState> = mutableState
        val configurations = mutableListOf<PrinterConfiguration>()
        var connectCalls = 0
        var disconnectCalls = 0
        var suspendCalls = 0
        var simulatorCalls = 0
        var closeCalls = 0

        override fun connect(configuration: PrinterConfiguration, configurationRevision: Long) {
            connectCalls++
            configurations += configuration
            mutableState.value = MqttSessionState(
                phase = MqttPhase.CONNECTING,
                source = TelemetrySource.LIVE_PRINTER,
                configurationRevision = configurationRevision,
            )
        }
        override fun disconnect() {
            disconnectCalls++
            mutableState.value = mutableState.value.copy(phase = MqttPhase.DISCONNECTED, diagnostic = null)
        }
        override fun suspendConnection() {
            suspendCalls++
            val previous = mutableState.value
            mutableState.value = previous.copy(
                phase = if (previous.phase == MqttPhase.FAILED) MqttPhase.FAILED else MqttPhase.DISCONNECTED,
                diagnostic = if (previous.phase == MqttPhase.FAILED) previous.diagnostic
                else "MQTT paused while BambuTV is in the background.",
            )
        }
        override fun startSimulator(scenario: cz.marsian.bambutv.data.printer.SimulatorScenario) {
            simulatorCalls++
            mutableState.value = MqttSessionState(phase = MqttPhase.SIMULATED, source = TelemetrySource.SIMULATOR)
        }
        override fun close() { closeCalls++ }
        fun setState(value: MqttSessionState) { mutableState.value = value }
    }

    private class FakeCamera : CameraSession {
        private val mutableState = MutableStateFlow(CameraSessionState())
        override val state: StateFlow<CameraSessionState> = mutableState
        val configurations = mutableListOf<PrinterConfiguration>()
        var connectCalls = 0
        var disconnectCalls = 0
        var suspendCalls = 0
        var closeCalls = 0

        override fun connect(configuration: PrinterConfiguration) {
            connectCalls++
            configurations += configuration
            mutableState.value = CameraSessionState(phase = CameraPhase.CONNECTING)
        }
        override fun disconnect() {
            disconnectCalls++
            mutableState.value = CameraSessionState(phase = CameraPhase.STOPPED)
        }
        override fun suspendPlayback() {
            suspendCalls++
            val previous = mutableState.value
            mutableState.value = if (previous.phase == CameraPhase.FAILED) {
                previous.copy(player = null, hasRenderedFrame = false)
            } else CameraSessionState(phase = CameraPhase.SUSPENDED)
        }
        override fun close() { closeCalls++ }
        fun setState(value: CameraSessionState) { mutableState.value = value }
    }
}
