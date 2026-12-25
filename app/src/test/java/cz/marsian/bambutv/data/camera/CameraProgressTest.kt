package cz.marsian.bambutv.data.camera

import androidx.media3.exoplayer.rtsp.RtspMediaSource.RtspPlaybackException
import cz.marsian.bambutv.data.session.ConnectionRetryPolicy
import cz.marsian.bambutv.data.session.FailureKind
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException

class CameraProgressTest {
    @Test
    fun startupAndFirstFrameHaveSeparateDeadlines() {
        val progress = CameraProgress(0)
        progress.surfaceAvailable(true, 0)
        assertNull(progress.failure(19_999))
        assertEquals("Camera startup timed out.", progress.failure(20_000)?.diagnostic)

        progress.playbackReady(true, 19_000)
        assertNull(progress.failure(38_999))
        assertEquals("Timed out waiting for the first camera frame.", progress.failure(39_000)?.diagnostic)
    }

    @Test
    fun readyWithoutNewFramesBecomesStaleThenStalled() {
        val progress = readyCamera()
        progress.renderedFrame(1_000)
        assertTrue(progress.isLive(3_999))
        assertFalse(progress.isLive(4_000))
        assertNull(progress.failure(12_999))
        assertEquals("Camera stopped rendering new frames.", progress.failure(13_000)?.diagnostic)
    }

    @Test
    fun briefBufferingRecoversWithFramesButProlongedBufferingExpires() {
        val progress = readyCamera()
        progress.renderedFrame(1_000)
        progress.playbackReady(false, 2_000)
        assertFalse(progress.isLive(2_000))
        assertNull(progress.failure(13_999))
        assertEquals("Camera buffering timed out.", progress.failure(14_000)?.diagnostic)
        progress.playbackReady(true, 14_000)
        assertFalse(progress.isLive(14_000))
        progress.renderedFrame(14_100)
        assertTrue(progress.isLive(14_100))
        progress.playbackReady(false, 14_200)
        progress.playbackReady(true, 14_300)
        assertFalse(progress.isLive(14_300))
    }

    @Test
    fun aSurfaceChangeSuspendsFrameChecksAndRequiresNewOutputToReturnLive() {
        val progress = readyCamera()
        progress.renderedFrame(1_000)
        progress.surfaceAvailable(false, 2_000)
        progress.renderedFrame(5_000)
        assertFalse(progress.isLive(30_000))
        assertNull(progress.failure(30_000))
        progress.surfaceAvailable(true, 40_000)
        assertNull(progress.failure(59_999))
        assertFalse(progress.isLive(42_000))
        progress.renderedFrame(42_000)
        assertTrue(progress.isLive(42_000))
    }

    @Test
    fun stableFrameProgressResetsTheBoundedRetryDelay() {
        val retry = ConnectionRetryPolicy()
        assertEquals(1_000L, retry.nextDelayMillis(FailureKind.TRANSIENT))
        assertEquals(2_000L, retry.nextDelayMillis(FailureKind.TRANSIENT))
        repeat(5) { retry.nextDelayMillis(FailureKind.TRANSIENT) }
        assertEquals(30_000L, retry.nextDelayMillis(FailureKind.TRANSIENT))
        val progress = readyCamera()
        progress.renderedFrame(0)
        assertFalse(progress.isStable(15_000))
        for (now in 3_000L..15_000L step 1_000L) progress.renderedFrame(now)
        assertFalse(progress.isStable(15_000))
        for (now in 16_000L..18_000L step 1_000L) progress.renderedFrame(now)
        assertTrue(progress.isStable(18_000))
        retry.reset()
        assertEquals(1_000L, retry.nextDelayMillis(FailureKind.TRANSIENT))
    }

    @Test
    fun cameraClassificationUsesProtocolStatusAndTypedCausesWithoutLeakingMessages() {
        assertEquals(FailureKind.TERMINAL, classify(RtspPlaybackException("DESCRIBE 401")))
        assertEquals(FailureKind.TERMINAL, classify(RtspPlaybackException("SETUP 461")))
        assertEquals(FailureKind.TRANSIENT, classify(RtspPlaybackException("DESCRIBE 503")))
        assertEquals(FailureKind.UNCLASSIFIED, classify(RtspPlaybackException("unexpected identifier 401")))
        val tls = SSLHandshakeException("connection failed")
        assertEquals(FailureKind.UNCLASSIFIED, classify(tls))
        tls.initCause(SocketException("reset"))
        assertEquals(FailureKind.TRANSIENT, classify(tls))
        assertEquals(FailureKind.TERMINAL, classify(CertificateException("synthetic certificate failure")))
        assertFalse(CameraFailureClassifier.classify(tls).diagnostic.contains("reset"))
    }

    @Test
    fun onlyTwoUnclassifiedRetriesAreAllowedEvenWithInterleavedTransientFailures() {
        val retry = ConnectionRetryPolicy()
        assertNull(retry.nextDelayMillis(FailureKind.TERMINAL))
        assertEquals(1_000L, retry.nextDelayMillis(FailureKind.UNCLASSIFIED))
        assertEquals(2_000L, retry.nextDelayMillis(FailureKind.TRANSIENT))
        assertEquals(4_000L, retry.nextDelayMillis(FailureKind.UNCLASSIFIED))
        assertNull(retry.nextDelayMillis(FailureKind.UNCLASSIFIED))
    }

    private fun classify(error: Throwable) = CameraFailureClassifier.classify(error).kind

    private fun readyCamera() = CameraProgress(0).apply {
        surfaceAvailable(true, 0)
        playbackReady(true, 0)
    }
}
