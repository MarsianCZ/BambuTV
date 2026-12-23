package cz.marsian.bambutv.data.session

import android.os.SystemClock

fun interface MonotonicClock {
    fun nowMillis(): Long
}

internal object AndroidMonotonicClock : MonotonicClock {
    override fun nowMillis(): Long = SystemClock.elapsedRealtime()
}

internal class RetryBackoffPolicy(
    private val delaysMillis: List<Long> = listOf(1_000, 2_000, 4_000, 8_000, 16_000, 30_000),
) {
    private var attempt = 0

    fun nextDelayMillis(): Long = delaysMillis[attempt.coerceAtMost(delaysMillis.lastIndex)].also { attempt++ }
    fun reset() { attempt = 0 }
    val attempts: Int get() = attempt
}
