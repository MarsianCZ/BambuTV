package cz.marsian.bambutv.data.session

import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.channels.ClosedChannelException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLPeerUnverifiedException

internal enum class FailureKind { TRANSIENT, TERMINAL, UNCLASSIFIED }

internal data class ConnectionFailure(val kind: FailureKind, val diagnostic: String)

internal fun Throwable.causeChain(): List<Throwable> = generateSequence(this) { it.cause }.take(12).toList()

internal fun List<Throwable>.containsTrustFailure(): Boolean = any {
    it is CertificateException || it is CertPathValidatorException || it is SSLPeerUnverifiedException
}

internal fun List<Throwable>.containsTransportFailure(): Boolean = any {
    it is SocketException || it is SocketTimeoutException || it is EOFException ||
        it is UnknownHostException || it is ClosedChannelException || it is TimeoutException
}

/** Known transient failures can recover indefinitely. Ambiguous failures share a small retry budget. */
internal class ConnectionRetryPolicy(
    private val backoff: RetryBackoffPolicy = RetryBackoffPolicy(),
) {
    private var unclassifiedRetries = 0
    val attempts: Int get() = backoff.attempts

    fun nextDelayMillis(kind: FailureKind): Long? = when (kind) {
        FailureKind.TERMINAL -> null
        FailureKind.TRANSIENT -> backoff.nextDelayMillis()
        FailureKind.UNCLASSIFIED -> if (unclassifiedRetries < 2) {
            unclassifiedRetries++
            backoff.nextDelayMillis()
        } else null
    }

    fun reset() {
        backoff.reset()
        unclassifiedRetries = 0
    }
}
