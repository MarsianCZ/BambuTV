package cz.marsian.bambutv.data.camera

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import cz.marsian.bambutv.data.configuration.PrinterConfiguration
import cz.marsian.bambutv.data.session.AndroidMonotonicClock
import cz.marsian.bambutv.data.session.ConnectionFailure
import cz.marsian.bambutv.data.session.ConnectionRetryPolicy
import cz.marsian.bambutv.data.session.FailureKind
import cz.marsian.bambutv.data.session.MonotonicClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class CameraPhase {
    STOPPED,
    CONNECTING,
    BUFFERING,
    PLAYING,
    REBUFFERING,
    RECONNECTING,
    FAILED,
    SUSPENDED,
}

internal data class CameraSessionState(
    val phase: CameraPhase = CameraPhase.STOPPED,
    val diagnostic: String? = null,
    val resolution: String? = null,
    val aspectRatio: Float? = null,
    val firstFrameMillis: Long? = null,
    val hasRenderedFrame: Boolean = false,
    val player: ExoPlayer? = null,
    val onSurfaceChanged: ((Any, Boolean) -> Unit)? = null,
)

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

    private val retry = ConnectionRetryPolicy()
    private var configuration: PrinterConfiguration? = null
    private var attempt: Attempt? = null
    private var reconnectTask: Runnable? = null
    private var watchdogTask: Runnable? = null
    private var closed = false

    private class Attempt(val startedAt: Long, val sockets: BambuTlsSocketFactory, val player: ExoPlayer) {
        val progress = CameraProgress(startedAt)
        var surface: Any? = null
        var hasVideoTrack = false
        var counters: DecoderCounters? = null
        var renderedCount = 0

        fun sampleFrames(): Boolean {
            val current = player.videoDecoderCounters
            current?.ensureUpdated()
            val count = current?.renderedOutputBufferCount ?: 0
            val advanced = count > if (current === counters) renderedCount else 0
            counters = current
            renderedCount = count
            return advanced
        }
    }

    override fun connect(configuration: PrinterConfiguration) = runOnMain {
        if (closed) return@runOnMain
        stop()
        this.configuration = configuration
        retry.reset()
        startAttempt(configuration)
    }

    private fun startAttempt(configuration: PrinterConfiguration) {
        val startedAt = clock.nowMillis()
        mutableState.value = CameraSessionState(
            phase = if (retry.attempts == 0) CameraPhase.CONNECTING else CameraPhase.RECONNECTING,
            diagnostic = if (retry.attempts > 0) "Camera reconnect attempt ${retry.attempts}." else null,
        )
        val endpoint = try {
            CameraEndpoint.create(configuration.host, configuration.serial, configuration.accessCode)
        } catch (_: IllegalArgumentException) {
            fail(ConnectionFailure(FailureKind.TERMINAL, "Enter a valid printer address, serial and access code."))
            return
        }
        try {
            val sockets = BambuTlsSocketFactory(appContext, endpoint.destinationHost, endpoint.deviceIdentity)
            val source = RtspMediaSource.Factory()
                .setForceUseRtpTcp(true)
                .setSocketFactory(sockets)
                .createMediaSource(MediaItem.fromUri(endpoint.mediaUri()))
            val player = ExoPlayer.Builder(appContext)
                .setWakeMode(C.WAKE_MODE_NONE)
                .build()
            val current = Attempt(startedAt, sockets, player)
            attempt = current
            mutableState.value = mutableState.value.copy(
                player = player,
                onSurfaceChanged = { surface, available -> surfaceChanged(current, surface, available) },
            )
            player.addListener(listenerFor(current))
            player.setMediaSource(source)
            player.prepare()
            player.playWhenReady = true
            scheduleWatchdog(current)
        } catch (error: Exception) {
            fail(CameraFailureClassifier.classify(error))
        }
    }

    override fun disconnect() = runOnMain {
        stop()
        mutableState.value = CameraSessionState()
    }

    override fun suspendPlayback() = runOnMain {
        val previous = mutableState.value
        stop()
        mutableState.value = if (previous.phase == CameraPhase.FAILED) previous else CameraSessionState(
            phase = CameraPhase.SUSPENDED,
            diagnostic = "Camera paused while BambuTV is in the background.",
        )
    }

    override fun close() = runOnMain {
        closed = true
        stop()
        mutableState.value = CameraSessionState()
    }

    private fun listenerFor(current: Attempt): Player.Listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (attempt !== current) return
            val now = clock.nowMillis()
            when (playbackState) {
                Player.STATE_READY -> {
                    current.progress.playbackReady(true, now)
                    updatePlaybackPhase(current, now)
                }
                Player.STATE_BUFFERING -> {
                    current.progress.playbackReady(false, now)
                    updatePlaybackPhase(current, now)
                }
                Player.STATE_ENDED -> fail(ConnectionFailure(FailureKind.TRANSIENT, "Camera stream ended."))
                Player.STATE_IDLE -> if (current.player.playerError == null) {
                    fail(ConnectionFailure(FailureKind.TRANSIENT, "Camera stream stopped."))
                }
            }
        }

        override fun onRenderedFirstFrame() {
            if (attempt !== current || current.surface == null) return
            val now = clock.nowMillis()
            recordFrame(current, now)
            updatePlaybackPhase(current, now)
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (attempt !== current || tracks.isEmpty) return
            if (tracks.isTypeSupported(C.TRACK_TYPE_VIDEO)) {
                current.hasVideoTrack = true
                updatePlaybackPhase(current, clock.nowMillis())
            } else {
                fail(ConnectionFailure(FailureKind.TERMINAL, "The camera stream has no supported video track."))
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (attempt === current && videoSize.width > 0 && videoSize.height > 0) {
                mutableState.value = mutableState.value.copy(
                    resolution = "${videoSize.width} × ${videoSize.height}",
                    aspectRatio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height,
                )
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (attempt === current) fail(CameraFailureClassifier.classify(error))
        }
    }

    private fun surfaceChanged(current: Attempt, surface: Any, available: Boolean) {
        if (attempt !== current || (!available && current.surface !== surface)) return
        val next = if (available) surface else null
        if (current.surface === next) return
        current.surface = next
        current.sampleFrames()
        current.progress.surfaceAvailable(available, clock.nowMillis())
        mutableState.value = mutableState.value.copy(hasRenderedFrame = false)
        if (current.player.playbackState != Player.STATE_IDLE) updatePlaybackPhase(current, clock.nowMillis())
    }

    private fun recordFrame(current: Attempt, now: Long) {
        current.progress.renderedFrame(now)
        val state = mutableState.value
        if (!state.hasRenderedFrame) {
            mutableState.value = state.copy(
                hasRenderedFrame = true,
                firstFrameMillis = state.firstFrameMillis ?: now - current.startedAt,
            )
        }
    }

    private fun updatePlaybackPhase(current: Attempt, now: Long) {
        val previous = mutableState.value
        if (!current.hasVideoTrack && !previous.hasRenderedFrame) return
        val phase = when {
            current.progress.isLive(now) -> CameraPhase.PLAYING
            previous.hasRenderedFrame -> CameraPhase.REBUFFERING
            else -> CameraPhase.BUFFERING
        }
        mutableState.value = previous.copy(
            phase = phase,
            diagnostic = when (phase) {
                CameraPhase.REBUFFERING -> "Camera temporarily interrupted. Showing the last frame."
                CameraPhase.BUFFERING -> if (retry.attempts > 0) "Camera reconnect attempt ${retry.attempts}." else null
                else -> null
            },
        )
    }

    private fun scheduleWatchdog(current: Attempt) {
        val task = Runnable {
            if (attempt !== current) return@Runnable
            val now = clock.nowMillis()
            if (current.sampleFrames() && current.surface != null) recordFrame(current, now)
            val failure = current.progress.failure(now)
            if (failure != null) {
                fail(failure)
            } else {
                if (current.progress.isStable(now)) retry.reset()
                if (current.player.playbackState != Player.STATE_IDLE) updatePlaybackPhase(current, now)
                scheduleWatchdog(current)
            }
        }
        watchdogTask = task
        mainHandler.postDelayed(task, 1_000)
    }

    private fun fail(failure: ConnectionFailure) {
        releaseAttempt()
        val config = configuration ?: return
        val delay = retry.nextDelayMillis(failure.kind)
        if (delay == null) {
            configuration = null
            mutableState.value = CameraSessionState(
                phase = CameraPhase.FAILED,
                diagnostic = "${failure.diagnostic} Manual retry required.",
            )
        } else {
            mutableState.value = CameraSessionState(
                phase = CameraPhase.RECONNECTING,
                diagnostic = "${failure.diagnostic} Retry ${retry.attempts} in ${delay / 1_000}s.",
            )
            val task = Runnable {
                reconnectTask = null
                if (configuration === config) startAttempt(config)
            }
            reconnectTask = task
            mainHandler.postDelayed(task, delay)
        }
    }

    private fun stop() {
        configuration = null
        reconnectTask?.let(mainHandler::removeCallbacks)
        reconnectTask = null
        releaseAttempt()
    }

    private fun releaseAttempt() {
        watchdogTask?.let(mainHandler::removeCallbacks)
        watchdogTask = null
        val previous = attempt ?: return
        attempt = null
        mutableState.value = mutableState.value.copy(player = null, onSurfaceChanged = null, hasRenderedFrame = false)
        previous.sockets.cancelPendingConnections()
        try {
            previous.player.release()
        } finally {
            previous.sockets.close()
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }
}
