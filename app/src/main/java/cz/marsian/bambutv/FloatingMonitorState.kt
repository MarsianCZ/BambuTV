package cz.marsian.bambutv

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** In-memory opt-in. A delayed or redelivered service intent cannot enable the monitor. */
internal class FloatingMonitorState {
    private var sequence = 0L
    private val mutableStatus = MutableStateFlow(Status())
    val status = mutableStatus.asStateFlow()

    data class Status(val request: Long? = null, val running: Boolean = false, val error: String? = null)

    fun requestStart(): Long {
        val request = ++sequence
        mutableStatus.value = Status(request = request)
        return request
    }

    fun confirmStart(request: Long, allowed: Boolean): Boolean {
        if (status.value.request != request) return false
        if (!allowed) {
            finish(request, "Allow display over other apps to use Floating monitor.")
            return false
        }
        mutableStatus.value = Status(request, running = true)
        return true
    }

    fun finish(request: Long, error: String? = null): Boolean {
        if (status.value.request != request) return false
        mutableStatus.value = Status(error = error)
        return true
    }
}
