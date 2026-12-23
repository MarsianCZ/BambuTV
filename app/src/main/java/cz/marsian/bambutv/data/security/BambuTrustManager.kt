package cz.marsian.bambutv.data.security

import android.content.Context
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Builds a per-connection trust manager from the app-bundled Bambu CA set. */
internal object BambuTrustManager {
    fun create(context: Context, certificateResource: Int, expectedIdentity: String): X509TrustManager =
        identityCheckingTrustManager(createFactory(context, certificateResource).trustManagers
            .filterIsInstance<X509TrustManager>().single(), expectedIdentity)

    fun createFactory(context: Context, certificateResource: Int): TrustManagerFactory {
        val certificates = context.resources.openRawResource(certificateResource).use {
            CertificateFactory.getInstance("X.509").generateCertificates(it).filterIsInstance<X509Certificate>()
        }
        require(certificates.isNotEmpty()) { "The bundled Bambu CA set is empty." }

        val trustStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            certificates.forEachIndexed { index, certificate -> setCertificateEntry("bambu-ca-$index", certificate) }
        }
        return TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(trustStore)
        }
    }

    internal fun identityCheckingTrustManager(
        caTrustManager: X509TrustManager,
        expectedIdentity: String,
    ): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
            caTrustManager.checkClientTrusted(chain, authType)
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            caTrustManager.checkServerTrusted(chain, authType)
            val leaf = chain.firstOrNull() ?: throw CertificateException("Printer supplied an empty certificate chain.")
            DeviceCertificateIdentity.verify(leaf, expectedIdentity)
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = caTrustManager.acceptedIssuers
    }

    fun contextForTrustManager(trustManager: X509TrustManager): SSLContext =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), SecureRandom()) }
}
