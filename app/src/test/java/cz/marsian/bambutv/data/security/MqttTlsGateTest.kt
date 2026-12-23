package cz.marsian.bambutv.data.security

import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import com.hivemq.client.mqtt.mqtt3.message.subscribe.suback.Mqtt3SubAckReturnCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cz.marsian.bambutv.data.printer.MqttFailureClassifier
import cz.marsian.bambutv.data.printer.MqttTlsPolicy
import cz.marsian.bambutv.data.printer.ReadOnlyReportSubscription
import java.io.InputStream
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

/** Local test-only TLS endpoints. No printer address, credentials or application data are used. */
class MqttTlsGateTest {
    @Test
    fun trustedCnOnlyCertificateCanReachMqttConnect() {
        val result = attempt("cn-only", "cn-only", "TVTEST123")
        assertTrue(result.clientFailure == null)
        assertTrue(result.observations.single().tlsHandshakeCompleted)
        assertTrue(result.observations.single().mqttConnectSeen)
        assertNull(result.observations.single().endpointFailure)
    }

    @Test
    fun untrustedCaIsRejectedBeforeMqttConnectIncludingExplicitRetry() {
        assertRejectedBeforeConnectOnEveryAttempt(
            serverFixture = "cn-only",
            trustedFixture = "untrusted",
            expectedIdentity = "TVTEST123",
            expectedHandshakeCompleted = false,
        )
    }

    @Test
    fun wrongSerialIsRejectedBeforeMqttConnectIncludingExplicitRetry() {
        assertRejectedBeforeConnectOnEveryAttempt(
            serverFixture = "cn-only",
            trustedFixture = "cn-only",
            expectedIdentity = "OTHER123",
            expectedHandshakeCompleted = true,
        )
    }

    @Test
    fun presentMismatchingSanTakesPrecedenceOverMatchingCnAndBlocksConnect() {
        assertRejectedBeforeConnectOnEveryAttempt(
            serverFixture = "san-mismatch",
            trustedFixture = "san-mismatch",
            expectedIdentity = "TVTEST123",
            expectedHandshakeCompleted = true,
        )
    }

    @Test
    fun matchingSanIsAcceptedWhenCnDiffers() {
        val result = attempt("san-match", "san-match", "TVTEST123")
        assertTrue(result.clientFailure == null)
        assertTrue(result.observations.single().tlsHandshakeCompleted)
        assertTrue(result.observations.single().mqttConnectSeen)
    }

    @Test
    fun subscribesOnlyToReportTopicAtQosZeroAfterConnAck() {
        val result = attempt(
            serverFixture = "cn-only",
            trustedFixture = "cn-only",
            expectedIdentity = "TVTEST123",
            expectedSubscriptionTopic = "device/TVTEST123/report",
        )
        assertTrue(result.clientFailure == null)
        assertTrue(result.observations.single().mqttConnectSeen)
        assertTrue(result.observations.single().validReportSubscription)
    }

    @Test
    fun authenticationRefusalIsClassifiedAsTerminalAfterConnect() {
        val result = attempt("cn-only", "cn-only", "TVTEST123", refusedConnAckCode = 4)
        assertTrue(result.observations.single().mqttConnectSeen)
        assertTrue(MqttFailureClassifier.isAuthenticationFailure(requireNotNull(result.clientFailure)))
    }

    private fun assertRejectedBeforeConnectOnEveryAttempt(
        serverFixture: String,
        trustedFixture: String,
        expectedIdentity: String,
        expectedHandshakeCompleted: Boolean,
    ) {
        // Two separate clients exercise the same production TLS policy on the retry path.
        val result = attempt(serverFixture, trustedFixture, expectedIdentity, connectionCount = 2)
        assertEquals(2, result.observations.size)
        assertTrue("Each client attempt must fail TLS or peer identity validation", result.clientFailures.size == 2)
        result.clientFailures.forEach { failure ->
            assertTrue("Unexpected endpoint/client infrastructure failure: $failure", isTlsRejection(failure))
        }
        result.observations.forEach { observation ->
            assertEquals(expectedHandshakeCompleted, observation.tlsHandshakeCompleted)
            assertFalse("TLS-rejected client sent MQTT CONNECT", observation.mqttConnectSeen)
            assertNull("Unexpected TLS endpoint failure", observation.unexpectedFailure)
        }
    }

    private data class EndpointObservation(
        val tlsHandshakeCompleted: Boolean,
        val mqttConnectSeen: Boolean,
        val validReportSubscription: Boolean = false,
        val endpointFailure: Throwable? = null,
    ) {
        val unexpectedFailure: Throwable?
            get() = endpointFailure?.takeUnless { it is SSLException || it is java.io.EOFException || it is java.net.SocketException }
    }

    private data class AttemptResult(
        val clientFailure: Throwable?,
        val clientFailures: List<Throwable>,
        val observations: List<EndpointObservation>,
    )

    private fun attempt(
        serverFixture: String,
        trustedFixture: String,
        expectedIdentity: String,
        expectedSubscriptionTopic: String? = null,
        refusedConnAckCode: Int? = null,
        connectionCount: Int = 1,
    ): AttemptResult {
        val serverStore = loadStore(serverFixture)
        val serverContext = SSLContext.getInstance("TLS").apply {
            val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(serverStore, TEST_PASSWORD.toCharArray())
            }
            init(keyManagers.keyManagers, null, SecureRandom())
        }
        val server = serverContext.serverSocketFactory.createServerSocket(0) as SSLServerSocket
        server.soTimeout = ENDPOINT_TIMEOUT_MS
        val endpointExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "bambutv-test-tls-endpoint").apply { isDaemon = true }
        }
        val endpoint = endpointExecutor.submit<List<EndpointObservation>> {
            buildList {
                repeat(connectionCount) {
                    var handshakeCompleted = false
                    var connectSeen = false
                    var validSubscription = false
                    var endpointFailure: Throwable? = null
                    try {
                        (server.accept() as SSLSocket).use { socket ->
                            socket.soTimeout = ENDPOINT_TIMEOUT_MS
                            socket.startHandshake()
                            handshakeCompleted = true
                            val packet = readPacket(socket.inputStream)
                            connectSeen = packet?.first == MQTT_CONNECT_FIXED_HEADER
                            if (connectSeen) {
                                val returnCode = refusedConnAckCode ?: 0
                                socket.outputStream.write(byteArrayOf(0x20, 0x02, 0x00, returnCode.toByte()))
                                socket.outputStream.flush()
                                if (returnCode == 0 && expectedSubscriptionTopic != null) {
                                    val subscription = readPacket(socket.inputStream)
                                    if (subscription?.first == MQTT_SUBSCRIBE_FIXED_HEADER) {
                                        val body = subscription.second
                                        if (body.size >= 5) {
                                            val topicLength = ((body[2].toInt() and 0xff) shl 8) or (body[3].toInt() and 0xff)
                                            val topic = if (body.size == topicLength + 5) {
                                                String(body, 4, topicLength, StandardCharsets.UTF_8)
                                            } else ""
                                            validSubscription = topic == expectedSubscriptionTopic && body.last().toInt() == 0
                                            if (validSubscription) {
                                                socket.outputStream.write(byteArrayOf(0x90.toByte(), 0x03, body[0], body[1], 0x00))
                                                socket.outputStream.flush()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } catch (error: Throwable) {
                        endpointFailure = error
                    }
                    add(EndpointObservation(handshakeCompleted, connectSeen, validSubscription, endpointFailure))
                }
            }
        }

        val clientFailures = mutableListOf<Throwable>()
        var client: Mqtt3AsyncClient? = null
        try {
            repeat(connectionCount) {
                val tls = MqttTlsPolicy.create(trustManagerFactory(trustedFixture), expectedIdentity)
                client = MqttClient.builder()
                    .useMqttVersion3()
                    .identifier("synthetic-test-${UUID.randomUUID()}")
                    .serverHost("localhost")
                    .serverPort(server.localPort)
                    .sslConfig()
                    .trustManagerFactory(tls.trustManagerFactory)
                    .hostnameVerifier(tls.hostnameVerifier)
                    .applySslConfig()
                    .buildAsync()
                val connectOutcome = runCatching {
                    client!!.connectWith().keepAlive(60).cleanSession(true).send().get(5, TimeUnit.SECONDS)
                }
                connectOutcome.exceptionOrNull()?.let(clientFailures::add)
                if (connectOutcome.isSuccess && expectedSubscriptionTopic != null) {
                    val subAck = ReadOnlyReportSubscription.subscribe(client!!, "TVTEST123") { }
                        .get(5, TimeUnit.SECONDS)
                    if (subAck.returnCodes != listOf(Mqtt3SubAckReturnCode.SUCCESS_MAXIMUM_QOS_0)) {
                        clientFailures += IllegalStateException("Report subscription was not accepted at QoS 0.")
                    }
                }
                client?.let { runCatching { it.disconnect().get(1, TimeUnit.SECONDS) } }
                client = null
            }
            val observations = endpoint.get(ENDPOINT_TIMEOUT_MS.toLong() * connectionCount, TimeUnit.MILLISECONDS)
            return AttemptResult(clientFailures.firstOrNull(), clientFailures, observations)
        } finally {
            client?.let { runCatching { it.disconnect().get(1, TimeUnit.SECONDS) } }
            runCatching { server.close() }
            endpointExecutor.shutdownNow()
        }
    }

    private fun isTlsRejection(error: Throwable): Boolean = generateSequence(error) { it.cause }
        .take(8)
        .any { it is SSLException || it is java.security.cert.CertificateException }

    private fun trustManagerFactory(fixture: String): TrustManagerFactory {
        val trustStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("synthetic-test-ca", loadStore(fixture).getCertificate("test"))
        }
        return TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trustStore) }
    }

    private fun loadStore(fixture: String): KeyStore = KeyStore.getInstance("PKCS12").apply {
        val relativePath = "tls-test/$fixture.p12"
        val resource = Thread.currentThread().contextClassLoader?.getResourceAsStream(relativePath)
            ?: javaClass.getResourceAsStream("/$relativePath")
            ?: sequenceOf(
                java.io.File("src/test/resources/$relativePath"),
                java.io.File("app/src/test/resources/$relativePath"),
            ).firstOrNull { it.isFile }?.inputStream()
            ?: error("Missing synthetic TLS fixture.")
        resource.use { load(it, TEST_PASSWORD.toCharArray()) }
    }

    private fun readPacket(input: InputStream): Pair<Int, ByteArray>? {
        val fixedHeader = input.read()
        if (fixedHeader < 0) return null
        val remainingLength = readRemainingLength(input)
        val body = ByteArray(remainingLength)
        var offset = 0
        while (offset < remainingLength) {
            val read = input.read(body, offset, remainingLength - offset)
            if (read < 0) return null
            offset += read
        }
        return fixedHeader to body
    }

    private fun readRemainingLength(input: InputStream): Int {
        var multiplier = 1
        var value = 0
        var digit: Int
        do {
            digit = input.read()
            if (digit < 0 || multiplier > 128 * 128 * 128) error("Invalid MQTT packet length.")
            value += (digit and 0x7f) * multiplier
            multiplier *= 128
        } while (digit and 0x80 != 0)
        return value
    }

    private companion object {
        const val TEST_PASSWORD = "synthetic-test-password"
        const val ENDPOINT_TIMEOUT_MS = 4_000
        const val MQTT_CONNECT_FIXED_HEADER = 0x10
        const val MQTT_SUBSCRIBE_FIXED_HEADER = 0x82
    }
}
