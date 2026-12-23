package cz.marsian.bambutv.data.printer

import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLSession
import javax.net.ssl.TrustManagerFactory
import cz.marsian.bambutv.data.security.DeviceCertificateIdentity

/** Shared production and test policy for the HiveMQ TLS configuration. */
internal data class MqttTlsOptions(
    val trustManagerFactory: TrustManagerFactory,
    val hostnameVerifier: HostnameVerifier,
)

internal object MqttTlsPolicy {
    fun create(trustManagerFactory: TrustManagerFactory, expectedIdentity: String): MqttTlsOptions =
        MqttTlsOptions(
            trustManagerFactory = trustManagerFactory,
            hostnameVerifier = HostnameVerifier { _, session ->
                runCatching {
                    val leaf = session.peerCertificates.firstOrNull() as? X509Certificate
                    leaf != null && DeviceCertificateIdentity.matchesIdentity(
                        leaf.subjectX500Principal,
                        leaf.subjectAlternativeNames,
                        expectedIdentity,
                    )
                }.getOrDefault(false)
            },
        )
}
