package cz.marsian.bambutv.presentation

import cz.marsian.bambutv.data.printer.Filament
import cz.marsian.bambutv.data.printer.MqttSessionState
import cz.marsian.bambutv.data.printer.TrayAddress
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
    val jobName: String,
    val nozzles: List<TemperatureDisplay>,
    val unassignedNozzle: TemperatureDisplay?,
    val bed: TemperatureDisplay,
    val ams: List<AmsDisplay>,
    val external: List<FilamentDisplay>,
)

internal data class TemperatureDisplay(val label: String, val values: String, val diameter: String = "—")

internal data class FilamentDisplay(
    val id: Int,
    val material: String,
    val rgb: Int?,
    val colorStale: Boolean,
    val active: Boolean = false,
)

internal data class AmsDisplay(
    val id: Int,
    val temperature: String,
    val trays: List<FilamentDisplay>,
    val stale: Boolean,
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

    fun temperature(field: String, value: Double?) = reading(field, value?.let(::celsius))
    val temperatures = telemetry.temperatures
    val nozzles = temperatures.extruders.toSortedMap().map { (id, extruder) ->
        val key = PrinterTelemetry.extruder(id)
        TemperatureDisplay(
            "Extruder $id",
            "${temperature("$key/actual", extruder.actualC)} / ${temperature("$key/target", extruder.targetC)}",
            reading("$key/diameter", extruder.nozzleDiameterMm?.let { "$it mm" }),
        )
    }
    val active = telemetry.ams.activeTray?.takeIf {
        val key = PrinterTelemetry.tray(it.moduleId, it.trayId)
        isFieldLive(PrinterTelemetry.ACTIVE_TRAY) && (isFieldLive(key) || isFieldLive("$key/occupied"))
    }
    fun filament(id: Int, value: Filament, key: String, isActive: Boolean = false): FilamentDisplay {
        val material = when {
            value.occupied == false -> reading("$key/occupied", "Not detected")
            value.material != null -> reading("$key/material", value.material)
            else -> "Unavailable"
        }
        return FilamentDisplay(id, material, value.rgb, value.rgb != null && !isFieldLive("$key/color"), isActive)
    }
    val modules = telemetry.ams.modules.toSortedMap().map { (id, module) ->
        val key = PrinterTelemetry.module(id)
        AmsDisplay(
            id,
            temperature("$key/temperature", module.temperatureC),
            module.trays.toSortedMap().map { (trayId, tray) ->
                filament(trayId, tray, PrinterTelemetry.tray(id, trayId), active == TrayAddress(id, trayId))
            },
            !isFieldLive(key),
        )
    }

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
        jobName = when {
            job.name == null -> "—"
            isFieldLive(PrinterTelemetry.JOB_NAME) -> job.name
            else -> "Stale · ${job.name}"
        },
        nozzles = nozzles,
        unassignedNozzle = if (temperatures.nozzleTemperatureC != null || temperatures.nozzleTargetC != null) {
            TemperatureDisplay("Nozzle (unassigned)",
                "${temperature(PrinterTelemetry.NOZZLE, temperatures.nozzleTemperatureC)} / " +
                    temperature(PrinterTelemetry.NOZZLE_TARGET, temperatures.nozzleTargetC))
        } else null,
        bed = TemperatureDisplay("Bed",
            "${temperature(PrinterTelemetry.BED, temperatures.bedTemperatureC)} / " +
                temperature(PrinterTelemetry.BED_TARGET, temperatures.bedTargetC)),
        ams = modules,
        external = telemetry.ams.externalSlots.toSortedMap().map { (id, slot) ->
            filament(id, slot, PrinterTelemetry.external(id))
        },
    )
}

private fun formatMinutes(minutes: Int): String =
    if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"

private fun celsius(value: Double): String =
    if (value % 1.0 == 0.0) "${value.toInt()} °C" else String.format(Locale.ROOT, "%.1f °C", value)
