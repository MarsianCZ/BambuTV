package cz.marsian.bambutv.data.camera

import android.content.Context
import cz.marsian.bambutv.R
import cz.marsian.bambutv.data.security.BambuTrustManager
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Routes Media3's RTSP socket to the user-entered address while using the serial as the TLS peer
 * identity. Media3 does not create TLS sockets from the RTSPS URI scheme itself, so this factory is
 * installed to upgrade its RTSP/RTP-interleaved TCP connection to TLS before RTSP bytes are sent.
 */
internal class BambuTlsSocketFactory(
    context: Context,
    destinationHost: String,
    expectedIdentity: String,
) : SSLSocketFactory() {
    private val delegate: SSLSocketFactory
    private val routeFactory: RoutedSocketFactory

    init {
        delegate = BambuTrustManager.contextForTrustManager(
            BambuTrustManager.create(context, R.raw.bambu_lab_camera_ca, expectedIdentity),
        ).socketFactory
        routeFactory = RoutedSocketFactory(delegate, destinationHost, expectedIdentity)
    }

    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    override fun createSocket(host: String, port: Int): Socket = routeFactory.createSocket(host, port)

    override fun createSocket(
        host: String,
        port: Int,
        localHost: InetAddress,
        localPort: Int,
    ): Socket = routeFactory.createSocket(host, port, localHost, localPort)

    override fun createSocket(): Socket =
        throw IOException("Unrouted TLS socket creation is disabled for printer playback.")

    override fun createSocket(address: InetAddress, port: Int): Socket =
        throw IOException("Printer playback requires the separate serial-based TLS identity.")

    override fun createSocket(
        address: InetAddress,
        port: Int,
        localAddress: InetAddress,
        localPort: Int,
    ): Socket = throw IOException("Printer playback requires a hostname-based TLS identity.")

    override fun createSocket(
        socket: Socket,
        host: String,
        port: Int,
        autoClose: Boolean,
    ): Socket = throw IOException("Pre-connected sockets are disabled for printer playback.")

    private class RoutedSocketFactory(
        private val tlsFactory: SSLSocketFactory,
        private val destinationHost: String,
        private val expectedIdentity: String,
    ) {
        fun createSocket(host: String, port: Int): Socket =
            createSocket(host, port, localAddress = null, localPort = 0)

        fun createSocket(
            host: String,
            port: Int,
            localAddress: InetAddress?,
            localPort: Int,
        ): Socket {
            if (!normalizeHost(host).equals(normalizeHost(destinationHost), ignoreCase = true)) {
                throw IOException("RTSP requested an unexpected printer address.")
            }

            val transport = Socket()
            try {
                if (localAddress != null) {
                    transport.bind(InetSocketAddress(localAddress, localPort))
                }
                transport.tcpNoDelay = true
                transport.connect(InetSocketAddress(destinationHost, port), CONNECT_TIMEOUT_MS)
                val secureSocket = tlsFactory.createSocket(
                    transport,
                    expectedIdentity,
                    port,
                    true,
                ) as SSLSocket
                secureSocket.soTimeout = CONNECT_TIMEOUT_MS
                secureSocket.startHandshake()
                secureSocket.soTimeout = 0
                return secureSocket
            } catch (error: Exception) {
                runCatching { transport.close() }
                throw error
            }
        }

        companion object {
            private const val CONNECT_TIMEOUT_MS = 8_000

            private fun normalizeHost(host: String): String = host.removeSurrounding("[", "]")
        }
    }
}
