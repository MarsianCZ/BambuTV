package cz.marsian.bambutv.presentation.camera

import android.view.ViewGroup
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import cz.marsian.bambutv.AppMuted
import cz.marsian.bambutv.AppText
import cz.marsian.bambutv.data.camera.CameraPhase
import cz.marsian.bambutv.data.camera.CameraSessionState
import cz.marsian.bambutv.data.printer.SimulatorScenario
import cz.marsian.bambutv.data.session.PrinterSessionOwnerState
import cz.marsian.bambutv.data.session.TelemetrySourceMode

internal fun cameraStatus(camera: CameraSessionState, owner: PrinterSessionOwnerState): String =
    if (owner.sourceMode == TelemetrySourceMode.SIMULATED) {
        when {
            !owner.mqttDesired -> "Simulation stopped"
            !owner.foreground -> "Simulation suspended"
            owner.simulatorScenario == SimulatorScenario.CAMERA_UNAVAILABLE -> "Simulated camera unavailable"
            owner.simulatorScenario == SimulatorScenario.CAMERA_INTERRUPTED -> "Simulated camera interrupted"
            else -> "Synthetic camera preview"
        }
    } else when (camera.phase) {
        CameraPhase.STOPPED -> "Camera unavailable"
        CameraPhase.CONNECTING -> "Connecting camera…"
        CameraPhase.BUFFERING -> "Waiting for camera image…"
        CameraPhase.PLAYING -> "Live camera"
        CameraPhase.REBUFFERING -> "Camera rebuffering…"
        CameraPhase.INTERRUPTED -> "Camera interrupted"
        CameraPhase.FAILED -> "Camera failed"
        CameraPhase.SUSPENDED -> "Camera suspended"
    }

@Composable
internal fun CameraPreview(
    camera: CameraSessionState,
    owner: PrinterSessionOwnerState,
    modifier: Modifier = Modifier,
) {
    val synthetic = owner.sourceMode == TelemetrySourceMode.SIMULATED && owner.foreground && owner.mqttDesired
    Box(modifier.background(Color(0xFF080B0E)), contentAlignment = Alignment.Center) {
        if (synthetic && owner.simulatorScenario != SimulatorScenario.CAMERA_UNAVAILABLE) {
            SyntheticImage(Modifier.aspectRatio(16f / 9f))
        } else if (owner.sourceMode != TelemetrySourceMode.SIMULATED) {
            camera.player?.let { CameraPlayer(it, Modifier.fillMaxSize()) }
        }
        if (synthetic || camera.phase != CameraPhase.PLAYING) {
            val label = cameraStatus(camera, owner)
            val imageVisible = camera.player != null && camera.hasRenderedFrame
            val showSyntheticImage = synthetic && owner.simulatorScenario != SimulatorScenario.CAMERA_UNAVAILABLE
            Text(
                if (imageVisible) "$label · Last frame" else label,
                modifier = Modifier
                    .align(if (showSyntheticImage) Alignment.TopStart else Alignment.Center)
                    .padding(16.dp)
                    .background(Color(0xEF111820), RoundedCornerShape(8.dp))
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                color = if (showSyntheticImage) AppText else AppMuted,
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@Composable
private fun CameraPlayer(player: ExoPlayer, modifier: Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            PlayerView(context).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                isFocusable = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
        },
        update = { it.player = player },
        onRelease = { it.player = null },
    )
}

@Composable
private fun SyntheticImage(modifier: Modifier) {
    Canvas(modifier) {
        fun point(x: Float, y: Float) = Offset(size.width * x, size.height * y)
        fun panel(color: Color, points: List<Offset>) {
            drawPath(Path().apply {
                moveTo(points.first().x, points.first().y)
                points.drop(1).forEach { lineTo(it.x, it.y) }
                close()
            }, color)
        }

        drawRect(Brush.verticalGradient(listOf(Color(0xFF2E424D), Color(0xFF10181F))))
        drawRect(Color(0xFF19262F), point(.14f, .12f), Size(size.width * .72f, size.height * .72f))
        drawLine(Color(0xFF78949F), point(.15f, .24f), point(.85f, .24f), size.height * .015f)
        drawLine(Color(0xFF526B76), point(.20f, .25f), point(.20f, .73f), size.height * .018f)
        drawLine(Color(0xFF526B76), point(.80f, .25f), point(.80f, .73f), size.height * .018f)
        panel(Color(0xFF4A626C), listOf(point(.29f, .59f), point(.71f, .59f), point(.85f, .85f), point(.15f, .85f)))
        for (line in 0..5) {
            val fraction = line / 5f
            val depth = .59f + .26f * fraction
            drawLine(Color(0xFF69828C), point(.29f - .14f * fraction, depth), point(.71f + .14f * fraction, depth))
            drawLine(Color(0xFF69828C), point(.29f + .42f * fraction, .59f), point(.15f + .70f * fraction, .85f))
        }
        panel(Color(0xFF488E78), listOf(point(.40f, .48f), point(.53f, .52f), point(.53f, .73f), point(.40f, .68f)))
        panel(Color(0xFF32705F), listOf(point(.53f, .52f), point(.62f, .46f), point(.62f, .66f), point(.53f, .73f)))
        panel(Color(0xFF88C4AB), listOf(point(.40f, .48f), point(.49f, .42f), point(.62f, .46f), point(.53f, .52f)))
        drawRect(Color(0xFF9BAEB6), point(.46f, .19f), Size(size.width * .08f, size.height * .16f))
        panel(Color(0xFFC7D5DB), listOf(point(.48f, .35f), point(.52f, .35f), point(.50f, .42f)))
    }
}
