package tv.bambutv.data.security

import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import com.hivemq.client.mqtt.mqtt3.message.subscribe.suback.Mqtt3SubAckReturnCode
import tv.bambutv.data.printer.MqttFailureClassifier
import tv.bambutv.data.printer.ReadOnlyReportSubscription
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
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
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

/** Local test-only TLS endpoints. No printer address, credentials or application data are used. */
class MqttTlsGateTest {
    @Test
    fun trustedCnOnlyCertificateCanReachMqttConnect() {
        assertTrue(connectAndObserveMqttConnect("cn-only", "cn-only", "TVTEST123"))
    }

    @Test
    fun untrustedCaIsRejectedBeforeMqttConnect() {
        assertFalse(connectAndObserveMqttConnect("cn-only", "untrusted", "TVTEST123"))
    }

    @Test
    fun wrongSerialIsRejectedBeforeMqttConnect() {
        assertFalse(connectAndObserveMqttConnect("cn-only", "cn-only", "OTHER123"))
    }

    @Test
    fun presentMismatchingSanTakesPrecedenceOverMatchingCn() {
        assertFalse(connectAndObserveMqttConnect("san-mismatch", "san-mismatch", "TVTEST123"))
    }

    @Test
    fun matchingSanIsAcceptedWhenCnDiffers() {
        assertTrue(connectAndObserveMqttConnect("san-match", "san-match", "TVTEST123"))
    }

    @Test
    fun subscribesOnlyToReportTopicAtQosZeroAfterConnAck() {
        assertTrue(
            connectAndObserveMqttConnect(
                serverFixture = "cn-only",
                trustedFixture = "cn-only",
                expectedIdentity = "TVTEST123",
                expectedSubscriptionTopic = "device/TVTEST123/report",
            ),
        )
    }

    @Test
    fun authenticationRefusalIsClassifiedAsTerminal() {
        assertTrue(
            connectAndObserveMqttConnect(
                serverFixture = "cn-only",
                trustedFixture = "cn-only",
                expectedIdentity = "TVTEST123",
                refusedConnAckCode = 4,
            ),
        )
    }

    private fun connectAndObserveMqttConnect(
        serverFixture: String,
        trustedFixture: String,
        expectedIdentity: String,
        expectedSubscriptionTopic: String? = null,
        refusedConnAckCode: Int? = null,
    ): Boolean {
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
        val endpoint = endpointExecutor.submit<Boolean> {
            try {
                (server.accept() as SSLSocket).use { socket ->
                    socket.soTimeout = ENDPOINT_TIMEOUT_MS
                    socket.startHandshake()
                    val connectPacket = readPacket(socket.inputStream) ?: return@submit false
                    if (connectPacket.first != MQTT_CONNECT_FIXED_HEADER) return@submit false
                    val returnCode = refusedConnAckCode ?: 0
                    socket.outputStream.write(byteArrayOf(0x20, 0x02, 0x00, returnCode.toByte()))
                    socket.outputStream.flush()
                    if (refusedConnAckCode != null) return@submit true
                    if (expectedSubscriptionTopic == null) return@submit true
                    val subscription = readPacket(socket.inputStream) ?: return@submit false
                    if (subscription.first != MQTT_SUBSCRIBE_FIXED_HEADER) return@submit false
                    val body = subscription.second
                    if (body.size < 5) return@submit false
                    val topicLength = ((body[2].toInt() and 0xff) shl 8) or (body[3].toInt() and 0xff)
                    if (body.size != topicLength + 5) return@submit false
                    val topic = String(body, 4, topicLength, StandardCharsets.UTF_8)
                    if (topic != expectedSubscriptionTopic || body.last().toInt() != 0) return@submit false
                    socket.outputStream.write(byteArrayOf(0x90.toByte(), 0x03, body[0], body[1], 0x00))
                    socket.outputStream.flush()
                    true
                }
            } catch (_: java.io.IOException) {
                false
            } finally {
                runCatching { server.close() }
            }
        }

        var client: Mqtt3AsyncClient? = null
        return try {
            val trustFactory = trustManagerFactory(trustedFixture)
            client = MqttClient.builder()
                .useMqttVersion3()
                .identifier("synthetic-test-${UUID.randomUUID()}")
                .serverHost("localhost")
                .serverPort(server.localPort)
                .sslConfig()
                .trustManagerFactory(trustFactory)
                .hostnameVerifier { _, session ->
                    runCatching {
                        val leaf = session.peerCertificates.firstOrNull() as? X509Certificate
                        leaf != null && DeviceCertificateIdentity.matchesIdentity(
                            leaf.subjectX500Principal,
                            leaf.subjectAlternativeNames,
                            expectedIdentity,
                        )
                    }.getOrElse {
                        false
                    }
                }
                .applySslConfig()
                .buildAsync()
            val connectOutcome = runCatching {
                client.connectWith().keepAlive(60).cleanSession(true).send().get(5, TimeUnit.SECONDS)
            }
            if (refusedConnAckCode != null) {
                endpoint.get(5, TimeUnit.SECONDS) &&
                    connectOutcome.exceptionOrNull()?.let(MqttFailureClassifier::isAuthenticationFailure) == true
            } else {
                val connected = connectOutcome.isSuccess
                val subscribed = if (connected && expectedSubscriptionTopic != null) {
                    runCatching {
                        val subAck = ReadOnlyReportSubscription.subscribe(client, "TVTEST123") { }
                            .get(5, TimeUnit.SECONDS)
                        subAck.returnCodes == listOf(Mqtt3SubAckReturnCode.SUCCESS_MAXIMUM_QOS_0)
                    }.getOrDefault(false)
                } else true
                endpoint.get(5, TimeUnit.SECONDS) && connected && subscribed
            }
        } finally {
            client?.let { runCatching { it.disconnect().get(1, TimeUnit.SECONDS) } }
            runCatching { server.close() }
            endpointExecutor.shutdownNow()
        }
    }

    private fun trustManagerFactory(fixture: String): TrustManagerFactory {
        val trustStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("synthetic-test-ca", loadStore(fixture).getCertificate("test"))
        }
        return TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(trustStore)
        }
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
