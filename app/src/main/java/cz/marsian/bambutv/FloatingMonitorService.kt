package cz.marsian.bambutv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import cz.marsian.bambutv.presentation.PictureInPictureScreen
import cz.marsian.bambutv.presentation.camera.CameraHost
import cz.marsian.bambutv.presentation.camera.LocalCameraHost
import cz.marsian.bambutv.presentation.dashboard
import cz.marsian.bambutv.presentation.forOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import kotlin.math.roundToInt

class FloatingMonitorService : Service() {
    private val app get() = application as BambuTvApplication
    private var monitoringScope: CoroutineScope? = null
    private var request: Long? = null
    private var panel: OverlayPanel? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val token = intent?.getLongExtra(EXTRA_REQUEST, 0) ?: 0
        when {
            intent?.action == ACTION_STOP && request == token -> stopMonitor()
            intent?.action == ACTION_START && app.floating.status.value.request == token -> {
                if (request != token) startMonitor(token)
            }
            request == null && app.floating.status.value.request == null -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun startMonitor(token: Long) {
        request = token
        val allowed = Settings.canDrawOverlays(this)
        if (!allowed) {
            app.floating.confirmStart(token, allowed = false)
            stopMonitor()
            return
        }
        try {
            val notification = notification(token)
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: RuntimeException) {
            stopMonitor("Android could not start Floating monitor. Try again while BambuTV is open.")
            return
        }

        app.floating.confirmStart(token, allowed = true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        monitoringScope = scope
        app.session.usage.acquire(this)
        scope.launch {
            app.activityVisible.collect { visible ->
                if (visible) hidePanel() else showPanel()
            }
        }
        scope.launch {
            while (isActive) {
                if (!Settings.canDrawOverlays(this@FloatingMonitorService)) {
                    stopMonitor(PERMISSION_LOST)
                    break
                }
                delay(1_000)
            }
        }
    }

    private fun showPanel() {
        if (panel != null || request != app.floating.status.value.request) return
        if (!Settings.canDrawOverlays(this)) {
            stopMonitor(PERMISSION_LOST)
            return
        }
        try {
            val display = checkNotNull(getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY))
            val displayContext = createDisplayContext(display)
            val context = if (Build.VERSION.SDK_INT >= 30) {
                displayContext.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            } else displayContext
            val window = OverlayPanel(context)
            panel = window
            app.surfaces.overlay = this
            window.show()
        } catch (_: RuntimeException) {
            stopMonitor("Floating monitor could not open on this TV.")
        }
    }

    private fun hidePanel() {
        app.surfaces.overlay = null
        panel?.close()
        panel = null
    }

    private fun stopMonitor(error: String? = null) {
        cleanup(error)
        stopSelf()
    }

    private fun cleanup(error: String? = null) {
        monitoringScope?.cancel()
        monitoringScope = null
        hidePanel()
        request?.let { app.floating.finish(it, error) }
        request = null
        app.session.usage.release(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun notification(token: Long): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Floating monitor", NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, FloatingMonitorService::class.java)
                .setAction(ACTION_STOP).putExtra(EXTRA_REQUEST, token),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("BambuTV Floating monitor")
            .setContentText("Printer monitoring is enabled")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Open BambuTV", open).build())
            .addAction(Notification.Action.Builder(null, "Stop monitor", stop).build())
            .build()
    }

    private inner class OverlayPanel(context: Context) : SavedStateRegistryOwner {
        private val lifecycleRegistry = LifecycleRegistry(this)
        private val savedState = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = lifecycleRegistry
        override val savedStateRegistry get() = savedState.savedStateRegistry
        private val windows = context.getSystemService(WindowManager::class.java)
        private val view = ComposeView(context)
        private val density = context.resources.displayMetrics.density
        private val opacity = if (Build.VERSION.SDK_INT >= 31) {
            minOf(0.8f, context.getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch)
        } else 0.8f

        fun show() {
            savedState.performRestore(null)
            lifecycleRegistry.currentState = Lifecycle.State.CREATED
            view.setViewTreeLifecycleOwner(this)
            view.setViewTreeSavedStateRegistryOwner(this)
            val coordinator = app.session.coordinator
            view.setContent {
                val owner by coordinator.state.collectAsState()
                val camera by coordinator.cameraState.collectAsState()
                val mqtt by coordinator.mqttState.collectAsState()
                val host = CameraHost(app.surfaces, this@FloatingMonitorService, floating = true)
                CompositionLocalProvider(LocalCameraHost provides host) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        PictureInPictureScreen(camera, owner, mqtt.forOwner(owner).dashboard(Instant.now()))
                    }
                }
            }
            windows.addView(view, WindowManager.LayoutParams(
                dp(252), dp(218), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            ).apply {
                title = "BambuTV Floating monitor"
                gravity = Gravity.TOP or Gravity.RIGHT
                x = dp(22)
                y = dp(22)
                alpha = opacity
            })
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        }

        fun close() {
            view.disposeComposition()
            if (view.parent != null) {
                // Permission loss or display removal can detach the window first.
                runCatching { windows.removeViewImmediate(view) }
            }
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED)) {
                lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
            }
        }

        private fun dp(value: Int) = (value * density).roundToInt()
    }

    internal companion object {
        private const val ACTION_START = "cz.marsian.bambutv.START_FLOATING_MONITOR"
        private const val ACTION_STOP = "cz.marsian.bambutv.STOP_FLOATING_MONITOR"
        private const val EXTRA_REQUEST = "request"
        private const val CHANNEL_ID = "floating_monitor"
        private const val NOTIFICATION_ID = 1
        private const val PERMISSION_LOST = "Allow display over other apps to use Floating monitor."

        fun startIntent(context: Context, token: Long) = Intent(context, FloatingMonitorService::class.java)
            .setAction(ACTION_START).putExtra(EXTRA_REQUEST, token)
    }
}
