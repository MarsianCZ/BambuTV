package tv.bambutv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import tv.bambutv.presentation.camera.CameraProofScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
                CameraProofScreen()
            }
        }
    }
}
