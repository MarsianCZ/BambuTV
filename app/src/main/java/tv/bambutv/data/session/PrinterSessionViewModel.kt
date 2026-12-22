package tv.bambutv.data.session

import android.content.Context
import androidx.lifecycle.ViewModel
import tv.bambutv.data.camera.Media3CameraSession
import tv.bambutv.data.printer.PrinterMqttSession

/** Retained across activity recreation; its channel resources are suspended at the foreground boundary. */
internal class PrinterSessionViewModel(context: Context) : ViewModel() {
    val coordinator = PrinterSessionCoordinator(
        mqtt = PrinterMqttSession(context.applicationContext),
        camera = Media3CameraSession(context.applicationContext),
    )

    override fun onCleared() {
        coordinator.close()
    }
}
