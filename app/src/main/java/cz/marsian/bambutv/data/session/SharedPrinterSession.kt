package cz.marsian.bambutv.data.session

import android.content.Context
import cz.marsian.bambutv.data.camera.Media3CameraSession
import cz.marsian.bambutv.data.configuration.DataStorePrinterConfigurationRepository
import cz.marsian.bambutv.data.printer.PrinterMqttSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Process-owned configuration and channels. Lifecycle calls are confined to the main thread. */
internal class SharedPrinterSession(context: Context) {
    val coordinator = PrinterSessionCoordinator(
        mqtt = PrinterMqttSession(context),
        camera = Media3CameraSession(context),
    )
    val setup = PrinterSetup(
        DataStorePrinterConfigurationRepository.get(context),
        coordinator,
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    )
    val usage = MonitoringSessionUsage(coordinator::onForeground, coordinator::onBackground)
}

internal class MonitoringSessionUsage(
    private val resume: () -> Unit,
    private val pause: () -> Unit,
) {
    private val owners = mutableSetOf<Any>()

    fun acquire(owner: Any) {
        if (owners.add(owner) && owners.size == 1) resume()
    }

    fun release(owner: Any) {
        if (owners.remove(owner) && owners.isEmpty()) pause()
    }
}
