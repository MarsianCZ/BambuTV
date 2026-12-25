package cz.marsian.bambutv.data.camera

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.ParserException
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import cz.marsian.bambutv.data.session.AndroidMonotonicClock
import cz.marsian.bambutv.data.session.MonotonicClock
import cz.marsian.bambutv.data.configuration.PrinterConfiguration
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException

internal enum class CameraPhase {
    STOPPED,
    CONNECTING,
    BUFFERING,
    PLAYING,
    REBUFFERING,
    INTERRUPTED,
    FAILED,
    SUSPENDED,
}

internal data class CameraSessionState(
    val phase: CameraPhase = CameraPhase.STOPPED,
    val diagnostic: String? = null,
    val resolution: String? = null,
    val firstFrameMillis: Long? = null,
    val hasRenderedFrame: Boolean = false,
    val player: ExoPlayer? = null,
) {
    val isActive: Boolean get() = phase in setOf(
        CameraPhase.CONNECTING, CameraPhase.BUFFERING, CameraPhase.PLAYING,
        CameraPhase.REBUFFERING, CameraPhase.INTERRUPTED,
    )
}

internal sealed interface CameraPlaybackEvent {
    data object Buffering : CameraPlaybackEvent
    data class IsPlaying(val value: Boolean) : CameraPlaybackEvent
    data class FirstFrame(val elapsedMillis: Long, val isPlaying: Boolean) : CameraPlaybackEvent
    data class VideoSize(val width: Int, val height: Int) : CameraPlaybackEvent
    data object Ended : CameraPlaybackEvent
    data object Interrupted : CameraPlaybackEvent
    data class Failed(val diagnostic: String) : CameraPlaybackEvent
}

internal object CameraPlaybackReducer {
    fun reduce(state: CameraSessionState, event: CameraPlaybackEvent): CameraSessionState {
        if (state.phase == CameraPhase.FAILED ||
            (state.phase == CameraPhase.INTERRUPTED && event !is CameraPlaybackEvent.Failed)
        ) return state
        return when (event) {
            CameraPlaybackEvent.Buffering -> state.copy(
                phase = if (state.hasRenderedFrame) CameraPhase.REBUFFERING else CameraPhase.BUFFERING,
                diagnostic = if (state.hasRenderedFrame) {
                    "Stream interrupted; the displayed image is the last decoded frame."
                } else null,
            )
            is CameraPlaybackEvent.IsPlaying -> if (event.value && state.hasRenderedFrame) {
                state.copy(phase = CameraPhase.PLAYING, diagnostic = null)
            } else if (!event.value && state.hasRenderedFrame) {
                state.copy(
                    phase = CameraPhase.REBUFFERING,
                    diagnostic = "Playback paused or interrupted; the displayed image is the last decoded frame.",
                )
            } else state
            is CameraPlaybackEvent.FirstFrame -> state.copy(
                phase = if (event.isPlaying) CameraPhase.PLAYING else CameraPhase.REBUFFERING,
                diagnostic = if (event.isPlaying) null else "Waiting for playback to advance.",
                hasRenderedFrame = true,
                firstFrameMillis = state.firstFrameMillis ?: event.elapsedMillis,
            )
            is CameraPlaybackEvent.VideoSize -> if (event.width > 0 && event.height > 0) {
                state.copy(resolution = "${event.width} × ${event.height}")
            } else state
            CameraPlaybackEvent.Ended -> state.copy(
                phase = CameraPhase.INTERRUPTED,
                diagnostic = "Camera stream ended. Retry to reconnect.",
            )
            CameraPlaybackEvent.Interrupted -> state.copy(
                phase = CameraPhase.INTERRUPTED,
                diagnostic = "Camera stream stopped. Retry to reconnect.",
            )
            is CameraPlaybackEvent.Failed -> state.copy(phase = CameraPhase.FAILED, diagnostic = event.diagnostic)
        }
    }
}

internal interface CameraSession : AutoCloseable {
    val state: StateFlow<CameraSessionState>
    fun connect(configuration: PrinterConfiguration)
    fun disconnect()
    fun suspendPlayback()
}

/** Media3 and printer TLS playback implementation, confined to the main looper. */
@UnstableApi
internal class Media3CameraSession(
    context: Context,
    private val clock: MonotonicClock = AndroidMonotonicClock,
) : CameraSession {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mutableState = MutableStateFlow(CameraSessionState())
    override val state: StateFlow<CameraSessionState> = mutableState.asStateFlow()

    private var generation = 0L
    private var configuration: PrinterConfiguration? = null
    private var connectionStartedAt = 0L
    private var closed = false

    override fun connect(configuration: PrinterConfiguration) {
        runOnMain {
            if (closed) return@runOnMain
            generation++
            val currentGeneration = generation
            releasePlayer()
            this.configuration = configuration.copy()
            connectionStartedAt = clock.nowMillis()
            mutableState.value = CameraSessionState(phase = CameraPhase.CONNECTING)
            val endpoint = try {
                CameraEndpoint.create(configuration.host, configuration.serial, configuration.accessCode)
            } catch (error: IllegalArgumentException) {
                mutableState.value = CameraSessionState(
                    phase = CameraPhase.FAILED,
                    diagnostic = error.message ?: "Enter a valid printer address, serial and access code.",
                )
                return@runOnMain
            }
            try {
                val socketFactory = BambuTlsSocketFactory(
                    context = appContext,
                    destinationHost = endpoint.destinationHost,
                    expectedIdentity = endpoint.deviceIdentity,
                )
                val mediaSource = RtspMediaSource.Factory()
                    .setForceUseRtpTcp(true)
                    .setSocketFactory(socketFactory)
                    .createMediaSource(MediaItem.fromUri(endpoint.mediaUri()))
                val nextPlayer = ExoPlayer.Builder(appContext).build()
                mutableState.value = mutableState.value.copy(player = nextPlayer)
                nextPlayer.addListener(listenerFor(nextPlayer, currentGeneration, configuration))
                nextPlayer.setMediaSource(mediaSource)
                nextPlayer.prepare()
                nextPlayer.playWhenReady = true
            } catch (error: Exception) {
                if (currentGeneration == generation) {
                    releasePlayer()
                    mutableState.value = CameraSessionState(
                        phase = CameraPhase.FAILED,
                        diagnostic = sanitizeCameraError(error.message, listOf(configuration.accessCode, configuration.serial))
                            .ifBlank { "Could not create the secure camera connection." },
                    )
                }
            }
        }
    }

    override fun disconnect() {
        runOnMain {
            if (closed) return@runOnMain
            generation++
            configuration = null
            releasePlayer()
            mutableState.value = CameraSessionState(phase = CameraPhase.STOPPED)
        }
    }

    override fun suspendPlayback() {
        runOnMain {
            if (closed) return@runOnMain
            val previous = mutableState.value
            generation++
            configuration = null
            releasePlayer()
            mutableState.value = if (previous.phase == CameraPhase.FAILED || previous.phase == CameraPhase.INTERRUPTED) {
                previous.copy(
                    hasRenderedFrame = false,
                    player = null,
                    diagnostic = previous.diagnostic ?: "Camera requires manual retry.",
                )
            } else {
                CameraSessionState(
                    phase = CameraPhase.SUSPENDED,
                    diagnostic = "Camera paused while BambuTV is in the background.",
                )
            }
        }
    }

    override fun close() {
        runOnMain {
            if (closed) return@runOnMain
            generation++
            configuration = null
            releasePlayer()
            mutableState.value = CameraSessionState(phase = CameraPhase.STOPPED)
            closed = true
        }
    }

    private fun listenerFor(
        target: ExoPlayer,
        targetGeneration: Long,
        secrets: PrinterConfiguration,
    ): Player.Listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (!isCurrent(target, targetGeneration)) return
            if (playbackState == Player.STATE_BUFFERING) {
                reduce(CameraPlaybackEvent.Buffering)
            } else if (playbackState == Player.STATE_READY && mutableState.value.hasRenderedFrame && !target.isPlaying) {
                reduce(CameraPlaybackEvent.IsPlaying(false))
            } else if (playbackState == Player.STATE_ENDED) {
                reduce(CameraPlaybackEvent.Ended)
            } else if (playbackState == Player.STATE_IDLE && mutableState.value.hasRenderedFrame) {
                reduce(CameraPlaybackEvent.Interrupted)
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isCurrent(target, targetGeneration)) return
            reduce(CameraPlaybackEvent.IsPlaying(isPlaying))
        }

        override fun onRenderedFirstFrame() {
            if (!isCurrent(target, targetGeneration)) return
            reduce(CameraPlaybackEvent.FirstFrame(clock.nowMillis() - connectionStartedAt, target.isPlaying))
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (!isCurrent(target, targetGeneration)) return
            if (videoSize.width > 0 && videoSize.height > 0) {
                reduce(CameraPlaybackEvent.VideoSize(videoSize.width, videoSize.height))
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (!isCurrent(target, targetGeneration)) return
            reduce(CameraPlaybackEvent.Failed(playbackDiagnostic(error, listOf(secrets.accessCode, secrets.serial))))
        }
    }

    private fun playbackDiagnostic(error: PlaybackException, secrets: Collection<String>): String {
        val causes = generateSequence(error as Throwable?) { it.cause }.take(8).toList()
        if (causes.any { it is SSLHandshakeException || it is CertificateException }) {
            val tlsDetails = causes.mapNotNull { it.message }.joinToString(" ").lowercase()
            return when {
                "printer certificate identity does not match" in tlsDetails || "subject alternative" in tlsDetails || "hostname" in tlsDetails ->
                    "TLS rejected the printer identity. Check that the entered serial matches the printer certificate."
                "trust anchor" in tlsDetails || "certification path" in tlsDetails || "issuer" in tlsDetails ->
                    "TLS could not validate the certificate chain with the bundled Bambu CA certificates."
                "expired" in tlsDetails || "not yet valid" in tlsDetails ->
                    "TLS rejected the printer certificate because its validity period does not include the current date."
                else -> "TLS validation failed. Check the Bambu CA chain and that the entered serial matches the printer certificate."
            }
        }
        if (causes.any { it.message.orEmpty().contains("401") }) {
            return "The printer rejected the LAN access code during RTSP Digest authentication."
        }
        if (causes.any { it.message.orEmpty().contains("461") }) {
            return "The printer did not accept interleaved RTP over TCP."
        }
        if (causes.any { it is ParserException }) {
            return "Media3 could not parse the RTSP/SDP stream. H.264 playback requires SPS/PPS data in the SDP fmtp attribute."
        }
        val details = sanitizeCameraError(causes.mapNotNull { it.message }.joinToString(" — "), secrets)
        return if (details.isBlank()) {
            "Camera playback failed. Check network access, the access code and the printer stream."
        } else "Camera playback failed. $details"
    }

    private fun isCurrent(target: ExoPlayer, targetGeneration: Long): Boolean =
        !closed && targetGeneration == generation && mutableState.value.player === target

    private fun reduce(event: CameraPlaybackEvent) {
        mutableState.value = CameraPlaybackReducer.reduce(mutableState.value, event)
    }

    private fun releasePlayer() {
        val oldPlayer = mutableState.value.player
        if (oldPlayer != null) {
            mutableState.value = mutableState.value.copy(player = null)
            runCatching { oldPlayer.release() }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }
}
