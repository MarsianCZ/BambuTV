package cz.marsian.bambutv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import cz.marsian.bambutv.data.session.PrinterSessionViewModel
import cz.marsian.bambutv.presentation.MonitoringApp

class MainActivity : ComponentActivity() {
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
        val coordinator = sessionViewModel.coordinator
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
                MonitoringApp(coordinator)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        sessionViewModel.coordinator.onForeground()
    }

    override fun onStop() {
        sessionViewModel.coordinator.onBackground()
        super.onStop()
    }
}
