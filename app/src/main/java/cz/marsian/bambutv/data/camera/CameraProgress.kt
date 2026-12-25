package cz.marsian.bambutv.data.camera

import cz.marsian.bambutv.data.session.ConnectionFailure
import cz.marsian.bambutv.data.session.FailureKind

/** Monotonic watchdog for one Media3 attempt. The view reports only surface availability. */
internal class CameraProgress(private val startedAt: Long) {
    private var ready = false
    private var readySince = startedAt
    private var reachedReady = false
    private var bufferingSince = startedAt
    private var surfaceSince: Long? = null
    private var lastFrameAt: Long? = null
    private var advancingSince: Long? = null

    fun playbackReady(value: Boolean, now: Long) {
        if (ready && !value) {
            bufferingSince = now
            advancingSince = null
        }
        if (value && !ready) readySince = now
        ready = value
        reachedReady = reachedReady || ready
    }

    fun surfaceAvailable(value: Boolean, now: Long) {
        surfaceSince = if (value) now else null
        lastFrameAt = null
        advancingSince = null
    }

    fun renderedFrame(now: Long) {
        if (surfaceSince == null) return
        val last = lastFrameAt
        if (ready && (advancingSince == null || last == null || now - last >= STALE_MS)) advancingSince = now
        lastFrameAt = now
    }

    fun isLive(now: Long): Boolean =
        ready && lastFrameAt?.let { it >= readySince && now - it < STALE_MS } == true

    fun isStable(now: Long): Boolean =
        isLive(now) && advancingSince?.let { now - it >= STABLE_MS } == true

    fun failure(now: Long): ConnectionFailure? {
        val surface = surfaceSince
        val last = lastFrameAt
        val diagnostic = when {
            !reachedReady && now - startedAt >= STARTUP_MS -> "Camera startup timed out."
            reachedReady && !ready && now - bufferingSince >= STALL_MS -> "Camera buffering timed out."
            ready && surface != null && last == null && now - maxOf(surface, readySince) >= STARTUP_MS ->
                "Timed out waiting for the first camera frame."
            ready && last != null && now - last >= STALL_MS -> "Camera stopped rendering new frames."
            else -> return null
        }
        return ConnectionFailure(FailureKind.TRANSIENT, diagnostic)
    }

    private companion object {
        const val STARTUP_MS = 20_000L
        const val STALE_MS = 3_000L
        const val STALL_MS = 12_000L
        const val STABLE_MS = 15_000L
    }
}
