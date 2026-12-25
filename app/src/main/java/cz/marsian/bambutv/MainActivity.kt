package cz.marsian.bambutv

import android.app.AppOpsManager
import android.app.PictureInPictureParams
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import cz.marsian.bambutv.data.session.PrinterSessionViewModel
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

    private val sessionViewModel by lazy {
        ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(PrinterSessionViewModel::class.java))
                return PrinterSessionViewModel(application) as T
            }
        })[PrinterSessionViewModel::class.java]
    }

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
                MonitoringApp(
                    sessionViewModel.coordinator,
                    sessionViewModel.setup,
                    inPip = inPip,
                    pipAvailable = pipAvailable,
                    enterPip = ::enterMonitoringPip,
                    keepAwake = keepAwake,
                    toggleKeepAwake = {
                        keepAwake = !keepAwake
                        updateKeepScreenOn()
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // A visible PiP activity remains started even when another app has focus.
        sessionViewModel.coordinator.onForeground()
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
                    .setAspectRatio(Rational(4, 3))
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

    override fun onStop() {
        sessionViewModel.coordinator.onBackground()
        super.onStop()
    }
}
