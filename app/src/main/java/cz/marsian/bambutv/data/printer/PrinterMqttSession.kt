package cz.marsian.bambutv.data.printer

import android.content.Context
import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.exceptions.ConnectionClosedException
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import com.hivemq.client.mqtt.mqtt3.exceptions.Mqtt3ConnAckException
import com.hivemq.client.mqtt.mqtt3.exceptions.Mqtt3SubAckException
import com.hivemq.client.mqtt.mqtt3.message.subscribe.suback.Mqtt3SubAckReturnCode
import com.hivemq.client.mqtt.mqtt3.message.connect.connack.Mqtt3ConnAckReturnCode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import cz.marsian.bambutv.R
import cz.marsian.bambutv.data.security.BambuTrustManager
import cz.marsian.bambutv.data.session.AndroidMonotonicClock
import cz.marsian.bambutv.data.session.MonotonicClock
import cz.marsian.bambutv.data.configuration.PrinterConfiguration
import cz.marsian.bambutv.data.session.ConnectionFailure
import cz.marsian.bambutv.data.session.ConnectionRetryPolicy
import cz.marsian.bambutv.data.session.FailureKind
import cz.marsian.bambutv.data.session.causeChain
import cz.marsian.bambutv.data.session.containsTransportFailure
import cz.marsian.bambutv.data.session.containsTrustFailure
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException

internal enum class MqttPhase {
    DISCONNECTED,
    CONNECTING,
    SUBSCRIBING,
    WAITING_FOR_DATA,
    LIVE,
    STALE,
    RECONNECTING,
    FAILED,
    SIMULATED,
}

internal enum class TelemetrySource { NONE, LIVE_PRINTER, SIMULATOR }

internal data class MqttSessionState(
    val phase: MqttPhase = MqttPhase.DISCONNECTED,
    val diagnostic: String? = null,
    val telemetry: PrinterTelemetry = PrinterTelemetry(),
    val retryAttempt: Int = 0,
    val source: TelemetrySource = TelemetrySource.NONE,
    val sourceIdentity: String? = null,
    val configurationRevision: Long = 0,
    val connectionStartedAtMillis: Long? = null,
    val clockMillis: Long = 0,
) {
    val simulated: Boolean get() = source == TelemetrySource.SIMULATOR

    fun isFieldLive(field: String): Boolean {
        val observed = telemetry.observedAtMillis[field] ?: return false
        if (simulated) return phase == MqttPhase.SIMULATED &&
            clockMillis - observed in 0..PrinterTelemetry.FRESHNESS_WINDOW_MS
        val connectedAt = connectionStartedAtMillis ?: return false
        return phase == MqttPhase.LIVE && source == TelemetrySource.LIVE_PRINTER &&
            observed >= connectedAt && clockMillis >= observed &&
            clockMillis - observed <= PrinterTelemetry.FRESHNESS_WINDOW_MS
    }
}

/** A source change drops the previous snapshot so fields can never cross provenance boundaries. */
internal fun MqttSessionState.selectSource(
    next: TelemetrySource,
    identity: String? = null,
): MqttSessionState {
    val identityChanged = next == TelemetrySource.LIVE_PRINTER && sourceIdentity != identity
    return if (source == next && !identityChanged) this else copy(
        telemetry = PrinterTelemetry(),
        source = next,
        sourceIdentity = identity,
        connectionStartedAtMillis = null,
    )
}

internal interface PrinterMqttChannel : AutoCloseable {
    val state: StateFlow<MqttSessionState>
    fun connect(configuration: PrinterConfiguration, configurationRevision: Long)
    fun resumeConnection(configuration: PrinterConfiguration, configurationRevision: Long) {
        val current = state.value
        if (current.configurationRevision != configurationRevision || current.phase != MqttPhase.FAILED) {
            connect(configuration, configurationRevision)
        }
    }
    fun disconnect()
    fun suspendConnection()
    fun startSimulator(scenario: SimulatorScenario)
}

/** Foreground MQTT owner. It only subscribes to the printer report topic and never publishes. */
internal class PrinterMqttSession(
    private val trustFactory: () -> javax.net.ssl.TrustManagerFactory,
    private val clock: MonotonicClock = AndroidMonotonicClock,
    private val simulatorTickMillis: Long = SIMULATOR_TICK_MILLIS,
    private val port: Int = 8883,
    private val stageTimeoutMillis: Long = 8_000,
    private val retryBackoff: ConnectionRetryPolicy = ConnectionRetryPolicy(),
) : PrinterMqttChannel {
    constructor(context: Context) : this({
        BambuTrustManager.createFactory(context.applicationContext, R.raw.bambu_lab_camera_ca)
    })

    private val executor = ScheduledThreadPoolExecutor(1) { runnable ->
        Thread(runnable, "bambutv-mqtt-session").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    private val reducer = PrinterTelemetryReducer()
    private val mutableState = MutableStateFlow(MqttSessionState())
    override val state: StateFlow<MqttSessionState> = mutableState.asStateFlow()

    private class Attempt(val telemetryBoundary: Long) {
        val cancelled = AtomicBoolean()
        lateinit var client: Mqtt3AsyncClient
        lateinit var connected: CompletableFuture<*>
        var receivedConnAck = false
        var pendingTelemetry: PrinterTelemetry? = null
    }

    private var attempt: Attempt? = null
    private var draining = CompletableFuture.completedFuture<Void>(null)
    private var connectWhenDrained: Long? = null
    private var subscriptionTimeout: ScheduledFuture<*>? = null
    private var generation = 0L
    private var configuration: PrinterConfiguration? = null
    private var running = false
    private var subscribed = false
    private var retryTask: ScheduledFuture<*>? = null
    private var simulatorTask: ScheduledFuture<*>? = null
    private var freshnessTask: ScheduledFuture<*>? = null

    override fun connect(configuration: PrinterConfiguration, configurationRevision: Long) {
        safelyExecute { startLive(configuration, configurationRevision) }
    }

    override fun resumeConnection(configuration: PrinterConfiguration, configurationRevision: Long) {
        safelyExecute {
            val current = mutableState.value
            if (current.configurationRevision != configurationRevision || current.phase != MqttPhase.FAILED) {
                startLive(configuration, configurationRevision)
            }
        }
    }

    private fun startLive(nextConfiguration: PrinterConfiguration, configurationRevision: Long) {
        generation++
        val currentGeneration = generation
        cancelScheduledWork()
        stopClient()
        val previous = mutableState.value
        val sourceState = if (previous.configurationRevision == configurationRevision) {
            previous.selectSource(TelemetrySource.LIVE_PRINTER, nextConfiguration.serial)
        } else MqttSessionState()
        running = true
        subscribed = false
        retryBackoff.reset()
        val now = clock.nowMillis()
        mutableState.value = mutableState.value.copy(
            phase = MqttPhase.CONNECTING,
            diagnostic = null,
            telemetry = sourceState.telemetry,
            retryAttempt = 0,
            source = TelemetrySource.LIVE_PRINTER,
            sourceIdentity = nextConfiguration.serial,
            configurationRevision = configurationRevision,
            connectionStartedAtMillis = null,
            clockMillis = now,
        )
        configuration = try {
            nextConfiguration.validated()
        } catch (_: IllegalArgumentException) {
            fail(currentGeneration, "Enter a valid printer address, serial and LAN access code.")
            return
        }
        connectAfterCleanup(currentGeneration)
    }

    override fun disconnect() {
        safelyExecute {
            generation++
            running = false
            subscribed = false
            configuration = null
            retryBackoff.reset()
            cancelScheduledWork()
            stopClient()
            val now = clock.nowMillis()
            mutableState.value = mutableState.value.copy(
                phase = MqttPhase.DISCONNECTED,
                diagnostic = null,
                retryAttempt = 0,
                connectionStartedAtMillis = null,
                clockMillis = now,
            )
        }
    }

    override fun suspendConnection() {
        safelyExecute {
            val previous = mutableState.value
            generation++
            running = false
            subscribed = false
            configuration = null
            cancelScheduledWork()
            stopClient()
            mutableState.value = previous.copy(
                phase = if (previous.phase == MqttPhase.FAILED) MqttPhase.FAILED else MqttPhase.DISCONNECTED,
                diagnostic = if (previous.phase == MqttPhase.FAILED) previous.diagnostic
                else "MQTT paused while BambuTV is in the background.",
                connectionStartedAtMillis = null,
                clockMillis = clock.nowMillis(),
            )
        }
    }

    /** Starts a fixture-driven source using the same JSON reducer as live reports. */
    override fun startSimulator(scenario: SimulatorScenario) {
        safelyExecute {
            generation++
            val currentGeneration = generation
            cancelScheduledWork()
            stopClient()
            configuration = null
            running = true
            subscribed = true
            retryBackoff.reset()
            var tick = 0
            mutableState.value = scenario.snapshot(reducer, clock.nowMillis(), tick)
            if (scenario.advances) {
                simulatorTask = executor.scheduleAtFixedRate({
                    if (isCurrent(currentGeneration)) {
                        mutableState.value = scenario.snapshot(reducer, clock.nowMillis(), ++tick)
                    }
                }, simulatorTickMillis, simulatorTickMillis, TimeUnit.MILLISECONDS)
            }
        }
    }

    override fun close() {
        if (executor.isShutdown) return
        executor.execute {
            generation++
            running = false
            subscribed = false
            configuration = null
            cancelScheduledWork()
            stopClient()
            mutableState.value = mutableState.value.copy(
                phase = MqttPhase.DISCONNECTED,
                diagnostic = null,
                connectionStartedAtMillis = null,
                clockMillis = clock.nowMillis(),
            )
        }
        executor.shutdown()
    }

    private fun connectAfterCleanup(currentGeneration: Long) {
        if (!isCurrent(currentGeneration)) return
        if (!draining.isDone) {
            connectWhenDrained = currentGeneration
            return
        }
        connectWhenDrained = null
        configuration?.let(::connectAttempt)
    }

    private fun connectAttempt(config: PrinterConfiguration) {
        val now = clock.nowMillis()
        val previous = mutableState.value
        // An older sample may share the same millisecond as a fast manual reconnect.
        val boundary = maxOf(now, (previous.telemetry.observedAtMillis.values.maxOrNull() ?: -1) + 1)
        val current = Attempt(boundary)
        val currentGeneration = generation
        mutableState.value = previous.copy(
            phase = if (retryBackoff.attempts == 0) MqttPhase.CONNECTING else MqttPhase.RECONNECTING,
            diagnostic = if (retryBackoff.attempts > 0) "MQTT reconnect attempt ${retryBackoff.attempts}." else null,
            retryAttempt = retryBackoff.attempts,
            connectionStartedAtMillis = null,
            clockMillis = now,
        )
        try {
            val tls = MqttTlsPolicy.create(trustFactory(), config.serial)
            current.client = MqttClient.builder()
                .useMqttVersion3()
                .identifier("bambutv-${UUID.randomUUID()}")
                .transportConfig()
                .serverHost(config.host)
                .serverPort(port)
                .socketConnectTimeout(stageTimeoutMillis, TimeUnit.MILLISECONDS)
                .mqttConnectTimeout(stageTimeoutMillis, TimeUnit.MILLISECONDS)
                .sslConfig()
                .trustManagerFactory(tls.trustManagerFactory)
                .hostnameVerifier { host, session ->
                    !current.cancelled.get() && tls.hostnameVerifier.verify(host, session)
                }
                .handshakeTimeout(stageTimeoutMillis, TimeUnit.MILLISECONDS)
                .applySslConfig()
                .applyTransportConfig()
                .addDisconnectedListener { context ->
                    safelyExecute {
                        if (attempt === current && current.receivedConnAck) {
                            handleFailure(context.cause ?: ConnectionClosedException("MQTT connection was interrupted."))
                        }
                    }
                }
                .buildAsync()
            current.connected = current.client.connectWith()
                .simpleAuth()
                .username("bblp")
                .password(config.accessCode.toByteArray(StandardCharsets.UTF_8))
                .applySimpleAuth()
                .keepAlive(60)
                .cleanSession(true)
                .send()
            attempt = current
            current.connected.whenComplete { _, error ->
                safelyExecute {
                    if (attempt !== current) return@safelyExecute
                    if (error != null) {
                        handleFailure(error)
                    } else {
                        current.receivedConnAck = true
                        subscribe(current, config.serial)
                    }
                }
            }
        } catch (_: Exception) {
            fail(currentGeneration, "Could not initialize the validated MQTT TLS client.")
        }
    }

    private fun subscribe(current: Attempt, serial: String) {
        mutableState.value = mutableState.value.copy(
            phase = MqttPhase.SUBSCRIBING,
            diagnostic = null,
            clockMillis = clock.nowMillis(),
        )
        subscriptionTimeout = executor.schedule({
            if (attempt === current) handleFailure(TimeoutException("MQTT subscription timed out."))
        }, stageTimeoutMillis, TimeUnit.MILLISECONDS)
        ReadOnlyReportSubscription.subscribe(current.client, serial) { publish ->
            if (!publish.isRetain) {
                val payload = String(publish.payloadAsBytes, StandardCharsets.UTF_8)
                safelyExecute {
                    if (attempt === current) applyReport(current, payload)
                }
            }
        }.whenComplete { subAck, error ->
            safelyExecute {
                if (attempt !== current) return@safelyExecute
                subscriptionTimeout?.cancel(false)
                subscriptionTimeout = null
                when {
                    error != null -> handleFailure(error)
                    subAck?.returnCodes != listOf(Mqtt3SubAckReturnCode.SUCCESS_MAXIMUM_QOS_0) ->
                        fail(generation, "The printer rejected the MQTT report subscription.")
                    else -> {
                        subscribed = true
                        current.pendingTelemetry?.let {
                            mutableState.value = mutableState.value.copy(telemetry = it)
                            current.pendingTelemetry = null
                        }
                        updatePostSubscribePhase(current.telemetryBoundary)
                        scheduleFreshnessCheck(current)
                    }
                }
            }
        }
    }

    private fun applyReport(attempt: Attempt, payload: String) {
        val current = mutableState.value
        val receivedAt = maxOf(clock.nowMillis(), attempt.telemetryBoundary)
        val reduction = reducer.reduce(attempt.pendingTelemetry ?: current.telemetry, payload, receivedAt)
        if (reduction.updatedFields.isEmpty()) return
        if (!subscribed) {
            attempt.pendingTelemetry = reduction.telemetry
            return
        }
        mutableState.value = current.copy(
            telemetry = reduction.telemetry,
            phase = MqttPhase.LIVE,
            diagnostic = null,
            clockMillis = receivedAt,
        )
    }

    private fun updatePostSubscribePhase(sessionStartedAt: Long) {
        val now = maxOf(clock.nowMillis(), sessionStartedAt)
        val hasFreshField = mutableState.value.telemetry.observedAtMillis.values.any {
            it >= sessionStartedAt && now >= it && now - it <= PrinterTelemetry.FRESHNESS_WINDOW_MS
        }
        mutableState.value = mutableState.value.copy(
            phase = if (hasFreshField) MqttPhase.LIVE
            else if (mutableState.value.telemetry.hasValues) MqttPhase.STALE else MqttPhase.WAITING_FOR_DATA,
            diagnostic = when {
                hasFreshField -> null
                mutableState.value.telemetry.hasValues -> "Connected; waiting for fresh report fields."
                else -> "Subscribed; waiting for printer reports."
            },
            connectionStartedAtMillis = sessionStartedAt,
            clockMillis = now,
        )
    }

    private fun scheduleFreshnessCheck(current: Attempt) {
        val subscribedAt = clock.nowMillis()
        freshnessTask = executor.scheduleAtFixedRate({
            if (attempt !== current) return@scheduleAtFixedRate
            updatePostSubscribePhase(current.telemetryBoundary)
            if (clock.nowMillis() - subscribedAt >= 15_000) retryBackoff.reset()
        }, 1, 1, TimeUnit.SECONDS)
    }

    private fun handleFailure(error: Throwable) {
        val failure = MqttFailureClassifier.classify(error)
        val delayMillis = retryBackoff.nextDelayMillis(failure.kind)
        if (delayMillis == null) {
            fail(generation, "${failure.diagnostic} Manual retry required.")
            return
        }
        stopClient()
        subscribed = false
        cancelFreshnessCheck()
        val currentGeneration = generation
        mutableState.value = mutableState.value.copy(
            phase = MqttPhase.RECONNECTING,
            diagnostic = "MQTT retry ${retryBackoff.attempts} in ${delayMillis / 1_000}s. ${failure.diagnostic}",
            retryAttempt = retryBackoff.attempts,
            connectionStartedAtMillis = null,
            clockMillis = clock.nowMillis(),
        )
        retryTask?.cancel(false)
        retryTask = executor.schedule({
            retryTask = null
            if (isCurrent(currentGeneration)) connectAfterCleanup(currentGeneration)
        }, delayMillis, TimeUnit.MILLISECONDS)
    }

    private fun fail(currentGeneration: Long, message: String) {
        if (!isCurrent(currentGeneration)) return
        running = false
        subscribed = false
        configuration = null
        stopClient()
        cancelScheduledWork()
        mutableState.value = mutableState.value.copy(
            phase = MqttPhase.FAILED,
            diagnostic = message,
            retryAttempt = retryBackoff.attempts,
            connectionStartedAtMillis = null,
            clockMillis = clock.nowMillis(),
        )
    }

    private fun stopClient() {
        subscriptionTimeout?.cancel(false)
        subscriptionTimeout = null
        val previous = attempt ?: return
        attempt = null
        previous.cancelled.set(true)
        previous.pendingTelemetry = null
        // HiveMQ's public disconnect works after CONNACK. Keep its bounded connect future
        // alive for cleanup and wait for any late connection to close before replacement.
        draining = previous.connected.handle { _, failure ->
            if (failure == null) previous.client.disconnect() else CompletableFuture.completedFuture<Void>(null)
        }.thenCompose { it }
        val cleanup = draining
        cleanup.whenComplete { _, _ ->
            safelyExecute {
                if (draining === cleanup) connectWhenDrained?.let(::connectAfterCleanup)
            }
        }
    }

    private fun cancelFreshnessCheck() {
        freshnessTask?.cancel(false)
        freshnessTask = null
    }

    private fun cancelScheduledWork() {
        connectWhenDrained = null
        retryTask?.cancel(false)
        retryTask = null
        simulatorTask?.cancel(false)
        simulatorTask = null
        cancelFreshnessCheck()
    }

    private fun isCurrent(currentGeneration: Long): Boolean = running && generation == currentGeneration

    private fun safelyExecute(block: () -> Unit) {
        if (executor.isShutdown) return
        runCatching { executor.execute(block) }
    }
}

internal object MqttFailureClassifier {
    fun classify(error: Throwable): ConnectionFailure {
        val causes = error.causeChain()
        val connAck = causes.filterIsInstance<Mqtt3ConnAckException>().firstOrNull()?.mqttMessage?.returnCode
        return when {
            causes.containsTrustFailure() || causes.any {
                it is SSLHandshakeException && it.message == "Hostname verification failed"
            } -> ConnectionFailure(FailureKind.TERMINAL, "MQTT TLS rejected the printer certificate or serial.")
            connAck in listOf(Mqtt3ConnAckReturnCode.BAD_USER_NAME_OR_PASSWORD, Mqtt3ConnAckReturnCode.NOT_AUTHORIZED) ->
                ConnectionFailure(FailureKind.TERMINAL, "The printer rejected the MQTT access code.")
            connAck in listOf(Mqtt3ConnAckReturnCode.UNSUPPORTED_PROTOCOL_VERSION, Mqtt3ConnAckReturnCode.IDENTIFIER_REJECTED) ->
                ConnectionFailure(FailureKind.TERMINAL, "The printer rejected the MQTT protocol or client identifier.")
            causes.any { it is Mqtt3SubAckException } ->
                ConnectionFailure(FailureKind.TERMINAL, "The printer rejected the MQTT report subscription.")
            connAck == Mqtt3ConnAckReturnCode.SERVER_UNAVAILABLE || causes.containsTransportFailure() || causes.any {
                it is ConnectionClosedException ||
                    it.javaClass.name == "io.netty.handler.ssl.SslHandshakeTimeoutException" ||
                    it is IOException && it.message in listOf(
                        "Timeout while waiting for CONNACK",
                        "Timeout while writing PINGREQ",
                        "Timeout while waiting for PINGRESP",
                    )
            } -> ConnectionFailure(FailureKind.TRANSIENT, "MQTT connection interrupted or timed out.")
            else -> ConnectionFailure(FailureKind.UNCLASSIFIED, "MQTT connection failed.")
        }
    }
}
