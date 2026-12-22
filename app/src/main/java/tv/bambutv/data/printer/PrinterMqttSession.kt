package tv.bambutv.data.printer

import android.content.Context
import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import com.hivemq.client.mqtt.mqtt3.exceptions.Mqtt3ConnAckException
import com.hivemq.client.mqtt.mqtt3.message.connect.connack.Mqtt3ConnAckReturnCode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tv.bambutv.R
import tv.bambutv.data.security.BambuTrustManager
import tv.bambutv.data.session.AndroidMonotonicClock
import tv.bambutv.data.session.MonotonicClock
import tv.bambutv.data.session.PrinterConfiguration
import tv.bambutv.data.session.RetryBackoffPolicy
import java.nio.charset.StandardCharsets
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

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
    val connectionStartedAtMillis: Long? = null,
    val clockMillis: Long = 0,
) {
    val simulated: Boolean get() = source == TelemetrySource.SIMULATOR

    fun isFieldLive(field: String): Boolean {
        if (simulated) return phase == MqttPhase.SIMULATED
        val observed = telemetry.observedAtMillis[field] ?: return false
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
    fun connect(configuration: PrinterConfiguration)
    fun disconnect()
    fun suspendConnection()
    fun startSimulator()
}

/** Foreground MQTT owner. It only subscribes to the printer report topic and never publishes. */
internal class PrinterMqttSession(
    context: Context,
    private val clock: MonotonicClock = AndroidMonotonicClock,
) : PrinterMqttChannel {
    private val appContext = context.applicationContext
    private val executor = ScheduledThreadPoolExecutor(1) { runnable ->
        Thread(runnable, "bambutv-mqtt-session").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    private val reducer = PrinterTelemetryReducer()
    private val mutableState = MutableStateFlow(MqttSessionState())
    override val state: StateFlow<MqttSessionState> = mutableState.asStateFlow()

    private var client: Mqtt3AsyncClient? = null
    private var generation = 0L
    private var configuration: PrinterConfiguration? = null
    private var running = false
    private var simulated = false
    private var subscribed = false
    private var retryBackoff = RetryBackoffPolicy()
    private var retryTask: ScheduledFuture<*>? = null
    private var simulatorTask: ScheduledFuture<*>? = null
    private var freshnessTask: ScheduledFuture<*>? = null

    override fun connect(configuration: PrinterConfiguration) {
        executor.execute { startLive(configuration) }
    }

    private fun startLive(nextConfiguration: PrinterConfiguration) {
        generation++
        val currentGeneration = generation
        cancelScheduledWork()
        stopClient()
        val sourceState = mutableState.value.selectSource(
            TelemetrySource.LIVE_PRINTER,
            identity = nextConfiguration.serial,
        )
        this.configuration = nextConfiguration.copy()
        running = true
        simulated = false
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
            connectionStartedAtMillis = null,
            clockMillis = now,
        )
        if (!validConfiguration(nextConfiguration)) {
            fail(currentGeneration, "Enter a valid printer address, serial and LAN access code.", terminal = true)
            return
        }
        connectAttempt(currentGeneration, nextConfiguration)
    }

    override fun disconnect() {
        safelyExecute {
            generation++
            running = false
            simulated = false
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
            simulated = false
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
    override fun startSimulator() {
        executor.execute {
            generation++
            val currentGeneration = generation
            cancelScheduledWork()
            stopClient()
            configuration = null
            running = true
            subscribed = true
            simulated = true
            retryBackoff.reset()
            val sourceState = mutableState.value.selectSource(TelemetrySource.SIMULATOR)
            mutableState.value = mutableState.value.copy(
                phase = MqttPhase.SIMULATED,
                diagnostic = "SIMULATED values; no printer connection is active.",
                telemetry = sourceState.telemetry,
                retryAttempt = 0,
                source = TelemetrySource.SIMULATOR,
                connectionStartedAtMillis = null,
                clockMillis = clock.nowMillis(),
            )
            var tick = 0
            simulatorTask = executor.scheduleAtFixedRate({
                if (!isCurrent(currentGeneration) || !simulated) return@scheduleAtFixedRate
                tick++
                val progress = 42 + (tick / 3).coerceAtMost(17)
                val layer = 118 + (tick / 2).coerceAtMost(35)
                val payload = """{"print":{"gcode_state":"RUNNING","mc_percent":$progress,"mc_remaining_time":74,"3D":{"layer_num":$layer,"total_layer_num":200},"nozzle_temper":218.5,"bed_temper":60,"ams":{"ams":[{},{}]}}}"""
                applyReport(payload, clock.nowMillis())
                mutableState.value = mutableState.value.copy(
                    phase = MqttPhase.SIMULATED,
                    diagnostic = "SIMULATED values; deterministic fixture is updating.",
                    source = TelemetrySource.SIMULATOR,
                    clockMillis = clock.nowMillis(),
                )
            }, 0, 2, TimeUnit.SECONDS)
        }
    }

    override fun close() {
        if (executor.isShutdown) return
        executor.execute {
            generation++
            running = false
            subscribed = false
            simulated = false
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

    private fun connectAttempt(
        currentGeneration: Long,
        attemptConfiguration: PrinterConfiguration,
    ) {
        if (!isCurrent(currentGeneration)) return
        val attemptStartedAt = clock.nowMillis()
        mutableState.value = mutableState.value.copy(
            phase = if (retryBackoff.attempts == 0) MqttPhase.CONNECTING else MqttPhase.RECONNECTING,
            diagnostic = null,
            retryAttempt = retryBackoff.attempts,
            connectionStartedAtMillis = attemptStartedAt,
            clockMillis = attemptStartedAt,
        )
        val nextClientReference = AtomicReference<Mqtt3AsyncClient?>()
        val nextClient = try {
            val tls = MqttTlsPolicy.create(
                BambuTrustManager.createFactory(appContext, R.raw.bambu_lab_camera_ca),
                attemptConfiguration.serial,
            )
            MqttClient.builder()
                .useMqttVersion3()
                .identifier("bambutv-${UUID.randomUUID()}")
                .serverHost(attemptConfiguration.host)
                .serverPort(MQTT_PORT)
                .sslConfig()
                .trustManagerFactory(tls.trustManagerFactory)
                .hostnameVerifier(tls.hostnameVerifier)
                .applySslConfig()
                .addDisconnectedListener { disconnectContext ->
                    safelyExecute {
                        val disconnectedClient = nextClientReference.get()
                        if (disconnectedClient != null && client === disconnectedClient && isCurrent(currentGeneration)) {
                            handleConnectionFailure(
                                currentGeneration,
                                attemptConfiguration,
                                attemptStartedAt,
                                disconnectContext.cause ?: IllegalStateException("MQTT connection was interrupted."),
                            )
                        }
                    }
                }
                .buildAsync()
        } catch (_: Exception) {
            fail(currentGeneration, "Could not initialize the validated MQTT TLS client.", terminal = true)
            return
        }
        nextClientReference.set(nextClient)
        client = nextClient
        nextClient.connectWith()
            .simpleAuth()
            .username("bblp")
            .password(attemptConfiguration.accessCode.toByteArray(StandardCharsets.UTF_8))
            .applySimpleAuth()
            .keepAlive(60)
            .cleanSession(true)
            .send()
            .whenComplete { _, error -> safelyExecute {
                if (!isCurrent(currentGeneration) || client !== nextClient) return@safelyExecute
                if (error != null) {
                    handleConnectionFailure(currentGeneration, attemptConfiguration, attemptStartedAt, error)
                    return@safelyExecute
                }
                mutableState.value = mutableState.value.copy(
                    phase = MqttPhase.SUBSCRIBING,
                    diagnostic = null,
                    clockMillis = clock.nowMillis(),
                )
                ReadOnlyReportSubscription.subscribe(nextClient, attemptConfiguration.serial) { publish ->
                    val payload = String(publish.payloadAsBytes, StandardCharsets.UTF_8)
                    safelyExecute {
                        if (isCurrent(currentGeneration) && client === nextClient) {
                            applyReport(payload, clock.nowMillis())
                        }
                    }
                }.whenComplete { subAck, subscribeError -> safelyExecute {
                    if (!isCurrent(currentGeneration) || client !== nextClient) return@safelyExecute
                    if (subscribeError != null || subAck == null ||
                        subAck.returnCodes != listOf(
                            com.hivemq.client.mqtt.mqtt3.message.subscribe.suback.Mqtt3SubAckReturnCode.SUCCESS_MAXIMUM_QOS_0,
                        )
                    ) {
                        handleConnectionFailure(
                            currentGeneration,
                            attemptConfiguration,
                            attemptStartedAt,
                            subscribeError ?: IllegalStateException("MQTT subscription was rejected."),
                        )
                    } else {
                        subscribed = true
                        retryBackoff.reset()
                        updatePostSubscribePhase(attemptStartedAt)
                        scheduleFreshnessCheck(currentGeneration, attemptStartedAt)
                    }
                } }
            } }
    }

    private fun applyReport(payload: String, receivedAt: Long) {
        val current = mutableState.value
        val reduction = reducer.reduce(current.telemetry, payload, receivedAt)
        if (reduction.updatedFields.isEmpty()) return
        mutableState.value = current.copy(
            telemetry = reduction.telemetry,
            phase = when {
                simulated -> MqttPhase.SIMULATED
                subscribed -> MqttPhase.LIVE
                else -> MqttPhase.SUBSCRIBING
            },
            diagnostic = when {
                simulated -> "SIMULATED values; deterministic fixture is updating."
                subscribed -> null
                else -> "Report received; waiting for successful subscription acknowledgement."
            },
            source = if (simulated) TelemetrySource.SIMULATOR else TelemetrySource.LIVE_PRINTER,
            clockMillis = receivedAt,
        )
    }

    private fun updatePostSubscribePhase(sessionStartedAt: Long) {
        val now = clock.nowMillis()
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

    private fun scheduleFreshnessCheck(currentGeneration: Long, sessionStartedAt: Long) {
        if (freshnessTask?.isCancelled == false && freshnessTask?.isDone == false) return
        freshnessTask = executor.scheduleAtFixedRate({
            if (!isCurrent(currentGeneration) || !subscribed || simulated) return@scheduleAtFixedRate
            val now = clock.nowMillis()
            val current = mutableState.value
            val hasFreshField = current.telemetry.observedAtMillis.values.any {
                it >= sessionStartedAt && now >= it && now - it <= PrinterTelemetry.FRESHNESS_WINDOW_MS
            }
            mutableState.value = current.copy(
                phase = if (hasFreshField) MqttPhase.LIVE
                else if (current.telemetry.hasValues) MqttPhase.STALE else MqttPhase.WAITING_FOR_DATA,
                diagnostic = if (hasFreshField || !current.telemetry.hasValues) null
                else "Last report is stale; waiting for new telemetry.",
                clockMillis = now,
            )
        }, 1, 1, TimeUnit.SECONDS)
    }

    private fun handleConnectionFailure(
        currentGeneration: Long,
        attemptConfiguration: PrinterConfiguration,
        sessionStartedAt: Long,
        error: Throwable,
    ) {
        if (MqttFailureClassifier.isTlsFailure(error)) {
            fail(currentGeneration, "TLS trust or printer identity validation failed. Check the serial and device certificate.", terminal = true)
        } else if (MqttFailureClassifier.isAuthenticationFailure(error)) {
            fail(currentGeneration, "The printer rejected the MQTT access code.", terminal = true)
        } else {
            retry(currentGeneration, attemptConfiguration, "MQTT connection failed; retrying automatically.")
        }
    }

    private fun retry(
        currentGeneration: Long,
        attemptConfiguration: PrinterConfiguration,
        message: String,
    ) {
        if (!isCurrent(currentGeneration)) return
        stopClient()
        subscribed = false
        cancelFreshnessCheck()
        val delayMillis = retryBackoff.nextDelayMillis()
        mutableState.value = mutableState.value.copy(
            phase = MqttPhase.RECONNECTING,
            diagnostic = message,
            retryAttempt = retryBackoff.attempts,
            source = TelemetrySource.LIVE_PRINTER,
            connectionStartedAtMillis = null,
            clockMillis = clock.nowMillis(),
        )
        retryTask?.cancel(false)
        retryTask = executor.schedule({
            if (isCurrent(currentGeneration)) connectAttempt(currentGeneration, attemptConfiguration)
        }, delayMillis, TimeUnit.MILLISECONDS)
    }

    private fun fail(currentGeneration: Long, message: String, terminal: Boolean) {
        if (!isCurrent(currentGeneration)) return
        running = false
        subscribed = false
        configuration = null
        stopClient()
        cancelScheduledWork()
        mutableState.value = mutableState.value.copy(
            phase = if (terminal) MqttPhase.FAILED else MqttPhase.RECONNECTING,
            diagnostic = message,
            retryAttempt = retryBackoff.attempts,
            source = if (simulated) TelemetrySource.SIMULATOR else mutableState.value.source,
            connectionStartedAtMillis = null,
            clockMillis = clock.nowMillis(),
        )
    }

    private fun stopClient() {
        val oldClient = client
        client = null
        if (oldClient != null) runCatching { oldClient.disconnect() }
    }

    private fun cancelFreshnessCheck() {
        freshnessTask?.cancel(false)
        freshnessTask = null
    }

    private fun cancelScheduledWork() {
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

    private fun validConfiguration(value: PrinterConfiguration): Boolean =
        value.host.trim().let { it.isNotBlank() && it.length <= 253 && it.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9.:-]{0,251}[A-Za-z0-9])?")) } &&
            value.serial.trim().matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,62}")) &&
            value.accessCode.isNotEmpty() && value.accessCode.none { it.code < 0x20 || it.code == 0x7f }

    private companion object {
        const val MQTT_PORT = 8883
    }
}

internal object MqttFailureClassifier {
    fun isTlsFailure(error: Throwable): Boolean = generateSequence(error) { it.cause }.take(8)
        .any { it is SSLException || it is java.security.cert.CertificateException }

    fun isAuthenticationFailure(error: Throwable): Boolean = generateSequence(error) { it.cause }
        .take(8)
        .filterIsInstance<Mqtt3ConnAckException>()
        .map { it.mqttMessage.returnCode }
        .any {
            it == Mqtt3ConnAckReturnCode.BAD_USER_NAME_OR_PASSWORD ||
                it == Mqtt3ConnAckReturnCode.NOT_AUTHORIZED
        }
}
