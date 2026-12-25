package cz.marsian.bambutv.presentation

internal object MonitoringWindowPolicy {
    // TV multitasking is officially supported from Android 14 on compatible devices.
    fun supportsPip(apiLevel: Int, systemFeature: Boolean): Boolean = apiLevel >= 34 && systemFeature

    // The user explicitly opts in for the current monitoring session. Never keep
    // the display awake on behalf of another app while BambuTV is in PiP.
    fun keepScreenOn(requested: Boolean, resumed: Boolean, inPip: Boolean): Boolean =
        requested && resumed && !inPip
}
