package cz.marsian.bambutv.presentation

import cz.marsian.bambutv.data.printer.MqttSessionState
import cz.marsian.bambutv.data.printer.PrinterTelemetry
import cz.marsian.bambutv.data.session.TelemetrySourceMode
import cz.marsian.bambutv.data.session.PrinterSessionOwnerState
import java.time.Instant
import java.util.Locale

internal data class DashboardState(
    val printer: String,
    val progress: String,
    val progressPercent: Int?,
    val progressFresh: Boolean,
    val remaining: String,
    val completion: Instant?,
    val layers: String,
    val nozzle: String,
    val bed: String,
    val ams: String,
)

internal fun MqttSessionState.forOwner(owner: PrinterSessionOwnerState): MqttSessionState =
    when {
        owner.sourceMode == TelemetrySourceMode.NONE -> MqttSessionState()
        owner.sourceMode == TelemetrySourceMode.LIVE && configurationRevision != owner.configurationRevision ->
            MqttSessionState()
        else -> forMode(owner.sourceMode)
    }

internal fun MqttSessionState.forMode(mode: TelemetrySourceMode): MqttSessionState =
    if (simulated != (mode == TelemetrySourceMode.SIMULATED)) MqttSessionState() else this

internal fun MqttSessionState.dashboard(now: Instant): DashboardState {
    val job = telemetry.job
    val state = job.state?.trim()?.uppercase(Locale.ROOT)
    val running = state == "RUNNING"
    fun reading(field: String, raw: String?): String = when {
        raw == null -> "—"
        isFieldLive(field) -> raw
        else -> "$raw · stale"
    }
    val remainingField = PrinterTelemetry.REMAINING
    val remaining = job.remainingMinutes.takeUnless { state in setOf("IDLE", "FINISH", "FAILED", "ERROR") }
    val completion = if (running && remaining != null && isFieldLive(PrinterTelemetry.STATE) &&
        isFieldLive(remainingField)
    ) {
        val age = clockMillis - telemetry.observedAtMillis.getValue(remainingField)
        now.plusSeconds(remaining * 60L).minusMillis(age)
    } else null
    val progressField = PrinterTelemetry.PROGRESS

    return DashboardState(
        printer = reading(PrinterTelemetry.STATE, when (state) {
            null -> null
            "RUNNING" -> "Printing"
            "PAUSE", "PAUSED" -> "Paused"
            "IDLE" -> "Idle"
            "FINISH" -> "Completed"
            "FAILED", "ERROR" -> "Printer error"
            "PREPARE" -> "Preparing"
            else -> "Unknown state"
        }),
        progress = reading(progressField, job.progressPercent?.let { "$it%" }),
        progressPercent = job.progressPercent,
        progressFresh = isFieldLive(progressField),
        remaining = reading(remainingField, remaining?.let(::formatMinutes)),
        completion = completion,
        layers = "${reading(PrinterTelemetry.LAYER, job.currentLayer?.toString())} / " +
            reading(PrinterTelemetry.TOTAL_LAYERS, job.totalLayers?.toString()),
        nozzle = reading(PrinterTelemetry.NOZZLE, telemetry.temperatures.nozzleTemperatureC?.let(::celsius)),
        bed = reading(PrinterTelemetry.BED, telemetry.temperatures.bedTemperatureC?.let(::celsius)),
        ams = reading(PrinterTelemetry.AMS_COUNT, telemetry.ams.reportedModuleCount?.let {
            if (it == 1) "1 module" else "$it modules"
        }),
    )
}

private fun formatMinutes(minutes: Int): String =
    if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"

private fun celsius(value: Double): String =
    if (value % 1.0 == 0.0) "${value.toInt()} °C" else String.format(Locale.ROOT, "%.1f °C", value)
