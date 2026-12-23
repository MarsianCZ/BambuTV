package cz.marsian.bambutv.data.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraPlaybackReducerTest {
    @Test
    fun loadingPlaybackRebufferAndRecoveryHaveDistinctStates() {
        var state = CameraSessionState(phase = CameraPhase.CONNECTING)
        state = CameraPlaybackReducer.reduce(state, CameraPlaybackEvent.Buffering)
        assertEquals(CameraPhase.BUFFERING, state.phase)
        assertFalse(state.hasRenderedFrame)

        state = CameraPlaybackReducer.reduce(state, CameraPlaybackEvent.FirstFrame(450, isPlaying = true))
        assertEquals(CameraPhase.PLAYING, state.phase)
        assertTrue(state.hasRenderedFrame)
        assertEquals(450L, state.firstFrameMillis)

        state = CameraPlaybackReducer.reduce(state, CameraPlaybackEvent.Buffering)
        assertEquals(CameraPhase.REBUFFERING, state.phase)
        assertTrue(state.diagnostic!!.contains("last decoded frame"))

        state = CameraPlaybackReducer.reduce(state, CameraPlaybackEvent.IsPlaying(true))
        assertEquals(CameraPhase.PLAYING, state.phase)
        assertEquals(null, state.diagnostic)
    }

    @Test
    fun failureDoesNotLabelTheRetainedFrameAsPlayingAndStopClearsIt() {
        val playing = CameraPlaybackReducer.reduce(
            CameraSessionState(phase = CameraPhase.PLAYING, hasRenderedFrame = true),
            CameraPlaybackEvent.Failed("synthetic playback failure"),
        )
        assertEquals(CameraPhase.FAILED, playing.phase)
        assertTrue(playing.hasRenderedFrame)
        assertFalse(playing.phase == CameraPhase.PLAYING)

        val stopped = CameraSessionState(phase = CameraPhase.STOPPED)
        assertFalse(stopped.hasRenderedFrame)
        assertEquals(CameraPhase.STOPPED, stopped.phase)
    }

    @Test
    fun playingCallbackWaitsForDecodedFrameAndSurfaceReplacementKeepsFirstFrameTime() {
        val buffering = CameraSessionState(phase = CameraPhase.BUFFERING)
        assertEquals(buffering, CameraPlaybackReducer.reduce(buffering, CameraPlaybackEvent.IsPlaying(true)))
        val playing = CameraPlaybackReducer.reduce(buffering, CameraPlaybackEvent.FirstFrame(250, true))
        assertEquals(CameraPhase.PLAYING, playing.phase)
        assertEquals(playing, CameraPlaybackReducer.reduce(playing, CameraPlaybackEvent.FirstFrame(950, true)))
    }

    @Test
    fun endedAndFailedStatesSurviveLatePlayerCallbacks() {
        val playing = CameraSessionState(phase = CameraPhase.PLAYING, hasRenderedFrame = true)
        val ended = CameraPlaybackReducer.reduce(playing, CameraPlaybackEvent.Ended)
        assertEquals(CameraPhase.INTERRUPTED, ended.phase)
        val failed = CameraPlaybackReducer.reduce(ended, CameraPlaybackEvent.Failed("Synthetic failure"))
        assertEquals(CameraPhase.FAILED, failed.phase)
        val callbacks = listOf(
            CameraPlaybackEvent.Buffering, CameraPlaybackEvent.IsPlaying(false),
            CameraPlaybackEvent.IsPlaying(true), CameraPlaybackEvent.FirstFrame(99, true),
            CameraPlaybackEvent.VideoSize(640, 360), CameraPlaybackEvent.Interrupted,
            CameraPlaybackEvent.Ended,
        )
        for (event in callbacks) {
            assertEquals(ended, CameraPlaybackReducer.reduce(ended, event))
            assertEquals(failed, CameraPlaybackReducer.reduce(failed, event))
        }
    }
}
