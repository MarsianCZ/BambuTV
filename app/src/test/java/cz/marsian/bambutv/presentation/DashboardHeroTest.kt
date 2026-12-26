package cz.marsian.bambutv.presentation

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class DashboardHeroTest {
    @Test
    fun cameraUsesTheLargestExactRatioThatFitsBothAxes() {
        assertEquals(IntSize(560, 315), dashboardCameraSize(575, 420))
        assertEquals(IntSize(480, 270), dashboardCameraSize(575, 278))
        assertEquals(IntSize(384, 216), dashboardCameraSize(575, 217))
        assertEquals(IntSize(0, 0), dashboardCameraSize(575, 8))
        assertEquals(IntSize(0, 0), dashboardCameraSize(15, 420))
    }
}
