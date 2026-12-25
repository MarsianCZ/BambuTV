package cz.marsian.bambutv

import android.app.Application
import cz.marsian.bambutv.data.session.SharedPrinterSession
import cz.marsian.bambutv.presentation.camera.CameraSurfaceHost
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class BambuTvApplication : Application() {
    internal val session by lazy { SharedPrinterSession(this) }
    internal val surfaces = CameraSurfaceHost()
    internal val floating = FloatingMonitorState()
    internal var askedForFloatingNotifications = false
    private val activities = linkedSetOf<MainActivity>()
    private val mutableActivityVisible = MutableStateFlow(false)
    internal val activityVisible = mutableActivityVisible.asStateFlow()

    internal fun activityStarted(activity: MainActivity) {
        activities.add(activity)
        surfaces.activity = activity
        mutableActivityVisible.value = true
        session.usage.acquire(activity)
    }

    internal fun activityStopped(activity: MainActivity) {
        activities.remove(activity)
        surfaces.activity = activities.lastOrNull()
        mutableActivityVisible.value = activities.isNotEmpty()
        session.usage.release(activity)
    }
}
