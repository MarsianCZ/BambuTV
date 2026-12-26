package cz.marsian.bambutv.presentation.camera

import android.view.LayoutInflater
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.ViewGroup
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import cz.marsian.bambutv.AppSurface
import cz.marsian.bambutv.CameraMatte
import cz.marsian.bambutv.AppMuted
import cz.marsian.bambutv.AppText
import cz.marsian.bambutv.R
import cz.marsian.bambutv.data.camera.CameraPhase
import cz.marsian.bambutv.data.camera.CameraSessionState
import cz.marsian.bambutv.data.printer.SimulatorScenario
import cz.marsian.bambutv.data.session.PrinterSessionOwnerState
import cz.marsian.bambutv.data.session.TelemetrySourceMode

internal const val SYNTHETIC_CAMERA_ASPECT_RATIO = 16f / 9f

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
        CameraPhase.STOPPED -> "Camera disconnected"
        CameraPhase.CONNECTING -> "Connecting camera…"
        CameraPhase.BUFFERING -> "Waiting for camera image…"
        CameraPhase.PLAYING -> "Live camera"
        CameraPhase.REBUFFERING -> "Camera rebuffering…"
        CameraPhase.RECONNECTING -> "Camera reconnecting…"
        CameraPhase.FAILED -> "Camera failed"
        CameraPhase.SUSPENDED -> "Camera suspended"
    }

@Composable
internal fun CameraPreview(
    camera: CameraSessionState,
    owner: PrinterSessionOwnerState,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    zoom: CameraZoom? = null,
) {
    val host = LocalCameraHost.current
    val synthetic = owner.sourceMode == TelemetrySourceMode.SIMULATED && owner.foreground && owner.mqttDesired
    val viewport = if (zoom != null) modifier.clipToBounds() else modifier
    Box(viewport.background(CameraMatte), contentAlignment = Alignment.Center) {
        if (synthetic && owner.simulatorScenario != SimulatorScenario.CAMERA_UNAVAILABLE) {
            val image = Modifier.aspectRatio(SYNTHETIC_CAMERA_ASPECT_RATIO)
            SyntheticImage(if (zoom == null) image else image.graphicsLayer {
                scaleX = zoom.scale
                scaleY = zoom.scale
                translationX = zoom.x
                translationY = zoom.y
            })
        } else if (owner.sourceMode != TelemetrySourceMode.SIMULATED) {
            camera.player?.let { player ->
                val useTexture = compact || zoom != null
                key(player, host.generation, useTexture) {
                    CameraPlayer(camera, Modifier.fillMaxSize(), useTexture, zoom)
                }
            }
        }
        if (owner.sourceMode == TelemetrySourceMode.SIMULATED || camera.phase != CameraPhase.PLAYING) {
            val label = cameraStatus(camera, owner)
            val imageVisible = camera.player != null && camera.hasRenderedFrame
            val showSyntheticImage = synthetic && owner.simulatorScenario != SimulatorScenario.CAMERA_UNAVAILABLE
            Text(
                when {
                    compact && showSyntheticImage && owner.simulatorScenario != SimulatorScenario.CAMERA_INTERRUPTED ->
                        "SIMULATED"
                    imageVisible -> "$label · Last frame"
                    else -> label
                },
                modifier = Modifier
                    .align(if (showSyntheticImage) Alignment.TopStart else Alignment.Center)
                    .padding(if (compact) 3.dp else 16.dp)
                    .background(AppSurface.copy(alpha = .94f), RoundedCornerShape(8.dp))
                    .padding(horizontal = if (compact) 5.dp else 14.dp, vertical = if (compact) 2.dp else 9.dp),
                color = if (showSyntheticImage) AppText else AppMuted,
                style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.titleMedium,
                maxLines = if (compact) 2 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@Composable
private fun CameraPlayer(camera: CameraSessionState, modifier: Modifier, useTexture: Boolean, zoom: CameraZoom?) {
    val host = LocalCameraHost.current
    val player = requireNotNull(camera.player)
    val surfaceChanged = camera.onSurfaceChanged
    val textureObserver = remember { TextureSurfaceObserver(host.surfaces, surfaceChanged) }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            // A texture composites with overlays and supports local transforms without replacing the surface.
            val view = if (useTexture) {
                LayoutInflater.from(context).inflate(R.layout.texture_camera_player, null) as PlayerView
            } else PlayerView(context)
            view.apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                isFocusable = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                if (useTexture) {
                    textureObserver.view = view
                    player.addListener(textureObserver)
                }
                if (zoom != null) {
                    clipChildren = false
                    (videoSurfaceView?.parent as? ViewGroup)?.clipChildren = false
                }
                (videoSurfaceView as? SurfaceView)?.holder?.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        if (host.surfaces.owns(view)) surfaceChanged?.invoke(holder, true)
                    }

                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        surfaceChanged?.invoke(holder, false)
                    }

                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                })
            }
        },
        update = { view ->
            val video = view.videoSurfaceView
            val holder = (video as? SurfaceView)?.holder
            host.surfaces.bind(host.token, view, player) {
                (holder ?: video)?.let { surfaceChanged?.invoke(it, false) }
            }
            if (useTexture) textureObserver.update()
            if (zoom != null && video is TextureView) {
                // Leave Media3's texture matrix (including video rotation) in place.
                video.scaleX = zoom.scale
                video.scaleY = zoom.scale
                video.translationX = zoom.x
                video.translationY = zoom.y
            }
            if (host.surfaces.owns(view) && holder?.surface?.isValid == true) {
                surfaceChanged?.invoke(holder, true)
            }
        },
        onRelease = { view ->
            if (useTexture) {
                player.removeListener(textureObserver)
                textureObserver.view = null
            }
            host.surfaces.release(view)
        },
    )
}
@UnstableApi
private class TextureSurfaceObserver(
    private val host: CameraSurfaceHost,
    private val surfaceChanged: ((Any, Boolean) -> Unit)?,
) : Player.Listener {
    var view: PlayerView? = null

    override fun onSurfaceSizeChanged(width: Int, height: Int) {
        update(width > 0 && height > 0)
    }

    // Media3 owns the TextureView listener and reports when the output surface changes size.
    fun update(hasOutput: Boolean = true) {
        val target = view ?: return
        if (!host.owns(target)) return
        val texture = target.videoSurfaceView as TextureView
        surfaceChanged?.invoke(texture, hasOutput && texture.isAvailable)
    }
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
