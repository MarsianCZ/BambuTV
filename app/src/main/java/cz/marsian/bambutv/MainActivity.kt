package cz.marsian.bambutv

import android.Manifest
import android.app.AppOpsManager
import android.app.PictureInPictureParams
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Rational
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import cz.marsian.bambutv.presentation.camera.CameraHost
import cz.marsian.bambutv.presentation.camera.LocalCameraHost
import cz.marsian.bambutv.presentation.MonitoringApp
import cz.marsian.bambutv.presentation.MonitoringWindowPolicy

class MainActivity : ComponentActivity() {
    private var keepAwake by mutableStateOf(false)
    private var inPip by mutableStateOf(false)
    private var resumed = false
    private var pipAvailable by mutableStateOf(false)

    private val pipSupported: Boolean
        get() = MonitoringWindowPolicy.supportsPip(
            Build.VERSION.SDK_INT,
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE),
        )

    private val app get() = application as BambuTvApplication
    private var explainFloatingPermission by mutableStateOf(false)
    private val requestNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private var surfaceGeneration by mutableStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keepAwake = savedInstanceState?.getBoolean("keepAwake") ?: false
        inPip = isInPictureInPictureMode
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = BambuGreen,
                    onPrimary = AppBackground,
                    background = AppBackground,
                    surface = AppSurface,
                    onSurface = AppText,
                ),
            ) {
                val floating by app.floating.status.collectAsState()
                CompositionLocalProvider(LocalCameraHost provides CameraHost(app.surfaces, this, surfaceGeneration)) {
                    MonitoringApp(
                        app.session.coordinator,
                        app.session.setup,
                        inPip = inPip,
                        pipAvailable = pipAvailable,
                        enterPip = ::enterMonitoringPip,
                        floating = floating,
                        toggleFloating = ::toggleFloatingMonitor,
                        explainFloatingPermission = explainFloatingPermission,
                        dismissFloatingPermission = { explainFloatingPermission = false },
                        openFloatingSettings = ::openFloatingSettings,
                        keepAwake = keepAwake,
                        toggleKeepAwake = {
                            keepAwake = !keepAwake
                            updateKeepScreenOn()
                        },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // A visible PiP activity remains started even when another app has focus.
        app.activityStarted(this)
        surfaceGeneration++
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        pipAvailable = canEnterPip()
        updateKeepScreenOn()
    }

    override fun onPause() {
        resumed = false
        updateKeepScreenOn()
        super.onPause()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        updateKeepScreenOn()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("keepAwake", keepAwake)
        super.onSaveInstanceState(outState)
    }

    private fun updateKeepScreenOn() {
        if (MonitoringWindowPolicy.keepScreenOn(keepAwake, resumed, inPip)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun enterMonitoringPip() {
        if (inPip || !resumed) return
        val entered = try {
            canEnterPip() && enterPictureInPictureMode(
                PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .setTitle("BambuTV")
                    .setSubtitle("Printer camera and status")
                    .setAutoEnterEnabled(false)
                    .build(),
            )
        } catch (_: IllegalStateException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!entered) {
            pipAvailable = canEnterPip()
            Toast.makeText(this, "Picture-in-picture is unavailable right now.", Toast.LENGTH_LONG).show()
        }
    }

    @Suppress("DEPRECATION")
    private fun canEnterPip(): Boolean {
        if (!pipSupported) return false
        val mode = getSystemService(AppOpsManager::class.java).unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_PICTURE_IN_PICTURE,
            Process.myUid(),
            packageName,
        )
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun toggleFloatingMonitor() {
        if (!resumed || inPip) return
        val current = app.floating.status.value
        current.request?.let { request ->
            app.floating.finish(request)
            stopService(Intent(this, FloatingMonitorService::class.java))
            return
        }
        if (canEnterPip()) return
        if (!Settings.canDrawOverlays(this)) {
            explainFloatingPermission = true
            return
        }
        val request = app.floating.requestStart()
        try {
            checkNotNull(startForegroundService(FloatingMonitorService.startIntent(this, request)))
        } catch (_: RuntimeException) {
            app.floating.finish(request, "Android could not start Floating monitor. Try again while BambuTV is open.")
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && !app.askedForFloatingNotifications &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            app.askedForFloatingNotifications = true
            requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun openFloatingSettings() {
        explainFloatingPermission = false
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: RuntimeException) {
            Toast.makeText(this, "Open Settings and allow BambuTV to display over other apps.", Toast.LENGTH_LONG).show()
        }
    }
    override fun onStop() {
        app.activityStopped(this)
        super.onStop()
    }
}
