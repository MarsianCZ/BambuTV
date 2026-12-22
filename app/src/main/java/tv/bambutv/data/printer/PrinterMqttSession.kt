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
import tv.bambutv.data.security.DeviceCertificateIdentity
import java.nio.charset.StandardCharsets
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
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

internal data class MqttSessionState(
    val phase: MqttPhase = MqttPhase.DISCONNECTED,
    val diagnostic: String? = null,
    val telemetry: PrinterTelemetry = PrinterTelemetry(),
    val retryAttempt: Int = 0,
    val simulated: Boolean = false,
    val connectionStartedAtMillis: Long? = null,
    val clockMillis: Long = System.currentTimeMillis(),
) {
    fun isFieldLive(field: String): Boolean {
        if (simulated) return true
        val observed = telemetry.observedAtMillis[field] ?: return false
        return phase == MqttPhase.LIVE && connectionStartedAtMillis != null &&
            observed >= connectionStartedAtMillis && clockMillis - observed <= PrinterTelemetry.FRESHNESS_WINDOW_MS
    }
}

/** Foreground MQTT owner. It only subscribes to the printer report topic and never publishes. */
internal class PrinterMqttSession(context: Context) : AutoCloseable {
    private val appContext = context.applicationContext
    private val executor = ScheduledThreadPoolExecutor(1) { runnable ->
        Thread(runnable, "bambutv-mqtt-session").apply { isDaemon = true }
    }
    private val reducer = PrinterTelemetryReducer()
    private val mutableState = MutableStateFlow(MqttSessionState())
    val state: StateFlow<MqttSessionState> = mutableState.asStateFlow()

    private var client: Mqtt3AsyncClient? = null
    private var generation = 0L
    private var host = ""
    private var serial = ""
    private var accessCode = ""
    private var running = false
    private var simulated = false
    private var retryAttempt = 0
    private var retryTask: java.util.concurrent.ScheduledFuture<*>? = null
    private var simulatorTask: java.util.concurrent.ScheduledFuture<*>? = null

    fun connect(host: String, serial: String, accessCode: String) {
        executor.execute {
            generation++
            val currentGeneration = generation
            cancelScheduledWork()
            stopClient()
            running = false
            simulated = false
            retryAttempt = 0
            val normalizedHost = host.trim()
            val normalizedSerial = serial.trim()
            if (!validHost(normalizedHost) || !validSerial(normalizedSerial) || !validAccessCode(accessCode)) {
                mutableState.value = mutableState.value.copy(
                    phase = MqttPhase.FAILED,
                    diagnostic = "Enter a valid printer address, serial and LAN access code.",
                    simulated = false,
                    connectionStartedAtMillis = null,
                )
                return@execute
            }
            this.host = normalizedHost
            this.serial = normalizedSerial
            this.accessCode = accessCode
            running = true
            mutableState.value = mutableState.value.copy(
                phase = MqttPhase.CONNECTING,
                diagnostic = null,
                retryAttempt = 0,
                simulated = false,
                connectionStartedAtMillis = null,
            )
            scheduleFreshnessCheck(currentGeneration)
            connectAttempt(currentGeneration)
        }
    }

    fun disconnect() {
        safelyExecute {
            generation++
            running = false
            simulated = false
            cancelScheduledWork()
            stopClient()
            mutableState.value = mutableState.value.copy(
                phase = MqttPhase.DISCONNECTED,
                diagnostic = null,
                retryAttempt = 0,
                simulated = false,
                connectionStartedAtMillis = null,
            )
        }
    }

    /** Starts a fixture-driven source using the same JSON reducer as live reports. */
    fun startSimulator() {
        executor.execute {
            generation++
            val currentGeneration = generation
            cancelScheduledWork()
            stopClient()
            running = true
            simulated = true
            retryAttempt = 0
            mutableState.value = mutableState.value.copy(
                phase = MqttPhase.SIMULATED,
                diagnostic = "SIMULATED values; no printer connection is active.",
                simulated = true,
                connectionStartedAtMillis = null,
            )
            var tick = 0
            simulatorTask = executor.scheduleAtFixedRate({
                if (!running || generation != currentGeneration || !simulated) return@scheduleAtFixedRate
                tick++
                val progress = 42 + (tick / 3).coerceAtMost(17)
                val layer = 118 + (tick / 2).coerceAtMost(35)
                val payload = """{"print":{"gcode_state":"RUNNING","mc_percent":$progress,"mc_remaining_time":74,"3D":{"layer_num":$layer,"total_layer_num":200},"nozzle_temper":218.5,"bed_temper":60,"ams":{"ams":[{},{}]}}}"""
                applyReport(payload, System.currentTimeMillis())
                mutableState.value = mutableState.value.copy(
                    phase = MqttPhase.SIMULATED,
                    diagnostic = "SIMULATED values; deterministic fixture is updating.",
                    simulated = true,
                )
            }, 0, 2, TimeUnit.SECONDS)
        }
    }

    override fun close() {
        disconnect()
        executor.shutdown()
    }

    private fun connectAttempt(currentGeneration: Long) {
        if (!isCurrent(currentGeneration)) return
        mutableState.value = mutableState.value.copy(
            phase = if (retryAttempt == 0) MqttPhase.CONNECTING else MqttPhase.RECONNECTING,
            diagnostic = null,
            retryAttempt = retryAttempt,
        )
        val nextClientReference = AtomicReference<Mqtt3AsyncClient?>()
        val nextClient = try {
            MqttClient.builder()
                .useMqttVersion3()
                .identifier("bambutv-${UUID.randomUUID()}")
                .serverHost(host)
                .serverPort(MQTT_PORT)
                .sslConfig()
                .trustManagerFactory(BambuTrustManager.createFactory(appContext, R.raw.bambu_lab_camera_ca))
                .hostnameVerifier { _, session ->
                    runCatching {
                        val leaf = session.peerCertificates.firstOrNull() as? X509Certificate
                        leaf != null && DeviceCertificateIdentity.matchesIdentity(
                            leaf.subjectX500Principal,
                            leaf.subjectAlternativeNames,
                            serial,
                        )
                    }.getOrDefault(false)
                }
                .applySslConfig()
                .addDisconnectedListener { disconnectContext ->
                    safelyExecute {
                        val disconnectedClient = nextClientReference.get()
                        if (disconnectedClient != null && client === disconnectedClient && isCurrent(currentGeneration)) {
                            handleConnectionFailure(
                                currentGeneration,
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
            .password(accessCode.toByteArray(StandardCharsets.UTF_8))
            .applySimpleAuth()
            .keepAlive(60)
            .cleanSession(true)
            .send()
            .whenComplete { connAck, error -> safelyExecute {
                if (!isCurrent(currentGeneration) || client !== nextClient) return@safelyExecute
                if (error != null) {
                    handleConnectionFailure(currentGeneration, error)
                    return@safelyExecute
                }
                mutableState.value = mutableState.value.copy(phase = MqttPhase.SUBSCRIBING, diagnostic = null)
                ReadOnlyReportSubscription.subscribe(nextClient, serial) { publish ->
                        val payload = String(publish.payloadAsBytes, StandardCharsets.UTF_8)
                        safelyExecute {
                            if (isCurrent(currentGeneration) && client === nextClient) {
                                applyReport(payload, System.currentTimeMillis())
                            }
                        }
                    }.whenComplete { subAck, subscribeError -> safelyExecute {
                        if (!isCurrent(currentGeneration) || client !== nextClient) return@safelyExecute
                        if (subscribeError != null || subAck.returnCodes.isEmpty() ||
                            subAck.returnCodes.any { it == com.hivemq.client.mqtt.mqtt3.message.subscribe.suback.Mqtt3SubAckReturnCode.FAILURE }
                        ) {
                            handleConnectionFailure(currentGeneration, subscribeError ?: IllegalStateException("MQTT subscription was rejected."))
                        } else {
                            mutableState.value = mutableState.value.copy(
                                phase = if (mutableState.value.telemetry.hasValues) MqttPhase.STALE else MqttPhase.WAITING_FOR_DATA,
                                diagnostic = if (mutableState.value.telemetry.hasValues) "Connected; waiting for fresh report fields." else "Subscribed; waiting for printer reports.",
                                connectionStartedAtMillis = System.currentTimeMillis(),
                            )
                        }
                    } }
            } }
    }

    private fun applyReport(payload: String, receivedAtMillis: Long) {
        val current = mutableState.value.telemetry
        val reduction = reducer.reduce(current, payload, receivedAtMillis)
        if (reduction.updatedFields.isEmpty()) return
        mutableState.value = mutableState.value.copy(
            telemetry = reduction.telemetry,
            phase = if (simulated) MqttPhase.SIMULATED else MqttPhase.LIVE,
            diagnostic = if (simulated) "SIMULATED values; deterministic fixture is updating." else null,
            simulated = simulated,
        )
    }

    private fun scheduleFreshnessCheck(currentGeneration: Long) {
        executor.scheduleAtFixedRate({
            if (!isCurrent(currentGeneration) || simulated) return@scheduleAtFixedRate
            val state = mutableState.value
            if (state.phase !in setOf(MqttPhase.WAITING_FOR_DATA, MqttPhase.LIVE, MqttPhase.STALE)) return@scheduleAtFixedRate
            val hasFreshField = state.telemetry.observedAtMillis.values.any {
                System.currentTimeMillis() - it <= PrinterTelemetry.FRESHNESS_WINDOW_MS &&
                    state.connectionStartedAtMillis?.let { connectedAt -> it >= connectedAt } == true
            }
            mutableState.value = state.copy(
                phase = if (hasFreshField) MqttPhase.LIVE else if (state.telemetry.hasValues) MqttPhase.STALE else MqttPhase.WAITING_FOR_DATA,
                diagnostic = if (hasFreshField || !state.telemetry.hasValues) null else "Last report is stale; waiting for new telemetry.",
                clockMillis = System.currentTimeMillis(),
            )
        }, 1, 1, TimeUnit.SECONDS)
    }

    private fun handleConnectionFailure(currentGeneration: Long, error: Throwable) {
        if (MqttFailureClassifier.isTlsFailure(error)) {
            fail(currentGeneration, "TLS trust or printer identity validation failed. Check the serial and device certificate.", terminal = true)
        } else if (MqttFailureClassifier.isAuthenticationFailure(error)) {
            fail(currentGeneration, "The printer rejected the MQTT access code.", terminal = true)
        } else {
            retry(currentGeneration, "MQTT connection failed; retrying automatically.")
        }
    }

    private fun retry(currentGeneration: Long, message: String) {
        if (!isCurrent(currentGeneration)) return
        stopClient()
        val delaySeconds = RETRY_DELAYS_SECONDS[retryAttempt.coerceAtMost(RETRY_DELAYS_SECONDS.lastIndex)]
        retryAttempt++
        mutableState.value = mutableState.value.copy(
            phase = MqttPhase.RECONNECTING,
            diagnostic = message,
            retryAttempt = retryAttempt,
            simulated = false,
            connectionStartedAtMillis = null,
        )
        retryTask?.cancel(false)
        retryTask = executor.schedule({ connectAttempt(currentGeneration) }, delaySeconds, TimeUnit.SECONDS)
    }

    private fun fail(currentGeneration: Long, message: String, terminal: Boolean) {
        if (!isCurrent(currentGeneration)) return
        stopClient()
        retryTask?.cancel(false)
        retryTask = null
        mutableState.value = mutableState.value.copy(
            phase = if (terminal) MqttPhase.FAILED else MqttPhase.RECONNECTING,
            diagnostic = message,
            simulated = false,
            connectionStartedAtMillis = null,
        )
    }

    private fun stopClient() {
        val oldClient = client
        client = null
        if (oldClient != null) runCatching { oldClient.disconnect() }
    }

    private fun cancelScheduledWork() {
        retryTask?.cancel(false)
        retryTask = null
        simulatorTask?.cancel(false)
        simulatorTask = null
    }

    private fun isCurrent(currentGeneration: Long): Boolean = running && generation == currentGeneration

    private fun safelyExecute(block: () -> Unit) {
        runCatching { executor.execute(block) }
    }

    private fun validHost(value: String): Boolean = value.isNotBlank() && value.length <= 253 &&
        value.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9.:-]{0,251}[A-Za-z0-9])?"))

    private fun validSerial(value: String): Boolean = value.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,62}"))

    private fun validAccessCode(value: String): Boolean = value.isNotEmpty() &&
        value.none { it.code < 0x20 || it.code == 0x7f }

    private companion object {
        const val MQTT_PORT = 8883
        val RETRY_DELAYS_SECONDS = listOf(1L, 2L, 4L, 8L, 16L, 30L)
    }
}

internal object MqttFailureClassifier {
    fun isTlsFailure(error: Throwable): Boolean = generateSequence(error) { it.cause }.take(8)
        .any { it is SSLException || it is java.security.cert.CertificateException }

    fun isAuthenticationFailure(error: Throwable): Boolean = generateSequence(error) { it.cause }.take(8)
        .filterIsInstance<Mqtt3ConnAckException>()
        .map { it.mqttMessage.returnCode }
        .any {
            it == Mqtt3ConnAckReturnCode.BAD_USER_NAME_OR_PASSWORD ||
                it == Mqtt3ConnAckReturnCode.NOT_AUTHORIZED
        }
}

