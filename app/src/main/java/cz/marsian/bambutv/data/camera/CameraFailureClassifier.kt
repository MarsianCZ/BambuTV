package cz.marsian.bambutv.data.camera

import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.rtsp.RtspMediaSource.RtspPlaybackException
import cz.marsian.bambutv.data.session.ConnectionFailure
import cz.marsian.bambutv.data.session.FailureKind
import cz.marsian.bambutv.data.session.causeChain
import cz.marsian.bambutv.data.session.containsTransportFailure
import cz.marsian.bambutv.data.session.containsTrustFailure

@UnstableApi
internal object CameraFailureClassifier {
    private val rtspStatus = Regex("[A-Z_]+ ([0-9]{3})")

    fun classify(error: Throwable): ConnectionFailure {
        val causes = error.causeChain()
        // Media3 1.11.1 exposes RTSP response status only in the exception message.
        val status = causes.filterIsInstance<RtspPlaybackException>().firstNotNullOfOrNull {
            rtspStatus.matchEntire(it.message.orEmpty())?.groupValues?.get(1)?.toInt()
        }
        val code = (error as? PlaybackException)?.errorCode
        return when {
            causes.containsTrustFailure() -> terminal("Camera TLS rejected the printer certificate or serial.")
            status in listOf(401, 403) -> terminal("Camera authentication was rejected. Check the LAN access code.")
            causes.any { it is java.net.ProtocolException } || status in listOf(404, 405, 415, 461, 501, 505) ||
                causes.filterIsInstance<RtspPlaybackException>().any {
                    it.message in listOf("DESCRIBE not supported.", "No playable track.")
                } || code in listOf(
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
                ) || causes.any { it is ParserException && !it.contentIsMalformed } ->
                terminal("Camera protocol or video format is unsupported.")
            causes.containsTransportFailure() || status in listOf(408, 454, 500, 502, 503, 504) ||
                code in listOf(
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                    PlaybackException.ERROR_CODE_TIMEOUT,
                ) -> ConnectionFailure(FailureKind.TRANSIENT, "Camera connection was interrupted.")
            else -> ConnectionFailure(FailureKind.UNCLASSIFIED, "Camera playback failed.")
        }
    }

    private fun terminal(diagnostic: String) = ConnectionFailure(FailureKind.TERMINAL, diagnostic)
}
