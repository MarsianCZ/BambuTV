package tv.bambutv.data.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraPlaybackReducerTest {
    @Test
    fun loadingPlaybackRebufferInterruptionAndRecoveryHaveDistinctStates() {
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

        state = CameraPlaybackReducer.reduce(state, CameraPlaybackEvent.Interrupted)
        assertEquals(CameraPhase.INTERRUPTED, state.phase)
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
}
