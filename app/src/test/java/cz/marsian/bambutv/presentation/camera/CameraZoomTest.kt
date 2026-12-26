package cz.marsian.bambutv.presentation.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraZoomTest {
    private val viewport = CameraViewport(800, 450, 16f / 9f)

    @Test
    fun zoomUsesQuarterStepsAndStopsAtBothLimits() {
        val original = CameraZoom()
        val levels = (0..10).runningFold(original) { zoom, _ -> zoom.zoomBy(1, viewport) }
        assertEquals(
            listOf(1f, 1.25f, 1.5f, 1.75f, 2f, 2.25f, 2.5f, 2.75f, 3f, 3f, 3f, 3f),
            levels.map { it.scale },
        )
        assertEquals("1.5×", levels[2].label)
        assertFalse(levels.last().canZoomIn)
        assertFalse(original.canZoomOut)
        assertEquals(original, original.zoomBy(-1, viewport))
    }

    @Test
    fun repeatedPanClampsAtEveryEdgeAndCannotMoveAtOneTimes() {
        val original = CameraZoom()
        assertEquals(original, original.panBy(1, -1, viewport))
        var zoom = original.zoomBy(4, viewport)
        repeat(30) { zoom = zoom.panBy(1, -1, viewport) }
        assertEquals(-400f, zoom.x, .01f)
        assertEquals(225f, zoom.y, .01f)
        repeat(30) { zoom = zoom.panBy(-1, 1, viewport) }
        assertEquals(400f, zoom.x, .01f)
        assertEquals(-225f, zoom.y, .01f)
    }

    @Test
    fun letterboxedImageOnlyPansAlongAxesThatOverflowAndClampsOnResize() {
        val wideImage = CameraViewport(800, 600, 2f)
        val zoom = CameraZoom().zoomBy(1, wideImage).panBy(30, 30, wideImage)
        assertEquals(-100f, zoom.x, .01f)
        assertEquals(0f, zoom.y, .01f)

        val smaller = CameraViewport(400, 200, 2f)
        assertEquals(-50f, zoom.clamp(smaller).x, .01f)
        val narrowerImage = CameraViewport(800, 600, 1f)
        assertEquals(0f, zoom.clamp(narrowerImage).x, .01f)
        assertEquals(-75f, zoom.panBy(0, 30, narrowerImage).y, .01f)
    }

    @Test
    fun reducingZoomReclampsPanAndResetRestoresCenteredOriginalScale() {
        val zoom = CameraZoom().zoomBy(8, viewport).panBy(30, 30, viewport)
        val reduced = zoom.zoomBy(-7, viewport)
        assertEquals(-100f, reduced.x, .01f)
        assertEquals(-56.25f, reduced.y, .01f)
        assertEquals(CameraZoom(), reduced.zoomBy(-1, viewport))
        assertTrue(zoom.canZoomOut)
        assertEquals(1f, CameraZoom().scale)
        assertEquals(0f, CameraZoom().x)
        assertEquals(0f, CameraZoom().y)
    }
}
