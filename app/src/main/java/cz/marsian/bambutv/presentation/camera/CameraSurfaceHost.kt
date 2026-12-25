package cz.marsian.bambutv.presentation.camera

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView

internal data class CameraHost(val surfaces: CameraSurfaceHost, val token: Any, val generation: Int = 0, val floating: Boolean = false)
internal val LocalCameraHost = staticCompositionLocalOf<CameraHost> { error("Missing camera host") }

/** Only the visible Activity, or its background replacement, can bind the shared player. */
@UnstableApi
internal class CameraSurfaceHost {
    var activity: Any? = null
        set(value) {
            field = value
            detachInactive()
        }
    var overlay: Any? = null
        set(value) {
            field = value
            detachInactive()
        }

    private val activeHost get() = activity ?: overlay
    private var binding: Binding? = null

    private data class Binding(val host: Any, val view: PlayerView, val player: Player, val detach: () -> Unit)

    fun bind(host: Any, view: PlayerView, player: Player, detach: () -> Unit) {
        if (host !== activeHost) return
        val old = binding
        if (old?.view === view && old.player === player) return
        binding = Binding(host, view, player, detach)
        old?.detach?.invoke()
        if (old?.player === player) {
            PlayerView.switchTargetView(player, old.view, view)
        } else {
            old?.view?.player = null
            view.player = player
        }
    }

    fun release(view: PlayerView) {
        if (binding?.view !== view) return
        val old = binding
        binding = null
        old?.detach?.invoke()
        view.player = null
    }

    fun owns(view: PlayerView) = binding?.view === view

    private fun detachInactive() {
        binding?.takeIf { it.host !== activeHost }?.let { release(it.view) }
    }
}
