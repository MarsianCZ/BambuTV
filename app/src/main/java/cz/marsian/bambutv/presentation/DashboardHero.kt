package cz.marsian.bambutv.presentation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

internal fun dashboardCameraSize(maxWidth: Int, maxHeight: Int): IntSize {
    // Whole 16 x 9 pixel units keep the measured viewport ratio exact.
    val units = minOf(maxWidth / 16, maxHeight / 9)
    return IntSize(units * 16, units * 9)
}

@Composable
internal fun DashboardHero(
    modifier: Modifier,
    camera: @Composable (Modifier) -> Unit,
    job: @Composable () -> Unit,
) {
    Layout(
        modifier = modifier,
        content = {
            Box(
                Modifier.testTag("dashboard_camera").semantics { testTagsAsResourceId = true }
                    .clip(RoundedCornerShape(10.dp)),
            ) {
                camera(Modifier.fillMaxSize())
            }
            Box { job() }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val gap = 24.dp.roundToPx().coerceAtMost(width)
        val availableWidth = width - gap
        // Reserve roughly a third of the row for the job. Give it any space the camera cannot use.
        val viewport = dashboardCameraSize(availableWidth * 2 / 3, height)
        val preview = measurables[0].measure(Constraints.fixed(viewport.width, viewport.height))
        val readings = measurables[1].measure(Constraints.fixed(availableWidth - viewport.width, height))
        layout(width, height) {
            preview.placeRelative(0, (height - viewport.height) / 2)
            readings.placeRelative(viewport.width + gap, 0)
        }
    }
}
