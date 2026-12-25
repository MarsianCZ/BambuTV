package cz.marsian.bambutv.data.printer

internal data class PrintJobTelemetry(
    val state: String? = null,
    val progressPercent: Int? = null,
    val remainingMinutes: Int? = null,
    val currentLayer: Int? = null,
    val totalLayers: Int? = null,
    val name: String? = null,
    internal val identifiers: Map<String, String> = emptyMap(),
)

internal data class ExtruderReadings(
    val actualC: Double? = null,
    val targetC: Double? = null,
    val nozzleDiameterMm: Double? = null,
)

internal data class TemperatureReadings(
    val nozzleTemperatureC: Double? = null,
    val bedTemperatureC: Double? = null,
    val nozzleTargetC: Double? = null,
    val bedTargetC: Double? = null,
    val extruders: Map<Int, ExtruderReadings> = emptyMap(),
)

internal data class Filament(
    val material: String? = null,
    val rgb: Int? = null,
    val occupied: Boolean? = null,
)

internal data class AmsModule(
    val temperatureC: Double? = null,
    val trays: Map<Int, Filament> = emptyMap(),
)

internal data class TrayAddress(val moduleId: Int, val trayId: Int)

internal data class AmsTelemetry(
    val modules: Map<Int, AmsModule> = emptyMap(),
    val externalSlots: Map<Int, Filament> = emptyMap(),
    internal val selectedTray: TrayAddress? = null,
) {
    val activeTray: TrayAddress?
        get() {
            val address = selectedTray ?: return null
            val tray = modules[address.moduleId]?.trays?.get(address.trayId) ?: return null
            return address.takeIf { modules.size == 1 && tray.occupied != false }
        }
}

internal data class PrinterTelemetry(
    val job: PrintJobTelemetry = PrintJobTelemetry(),
    val temperatures: TemperatureReadings = TemperatureReadings(),
    val ams: AmsTelemetry = AmsTelemetry(),
    val observedAtMillis: Map<String, Long> = emptyMap(),
) {
    val hasValues: Boolean
        get() = observedAtMillis.isNotEmpty()

    fun isLive(field: String, nowMillis: Long): Boolean =
        observedAtMillis[field]?.let { nowMillis - it in 0..FRESHNESS_WINDOW_MS } == true

    companion object {
        const val FRESHNESS_WINDOW_MS = 10_000L
        const val STATE = "state"
        const val PROGRESS = "progress"
        const val REMAINING = "remaining"
        const val LAYER = "layer"
        const val TOTAL_LAYERS = "totalLayers"
        const val JOB_NAME = "jobName"
        const val NOZZLE = "nozzle"
        const val NOZZLE_TARGET = "nozzleTarget"
        const val BED = "bed"
        const val BED_TARGET = "bedTarget"
        const val ACTIVE_TRAY = "activeTray"

        fun extruder(id: Int) = "extruder/$id"
        fun module(id: Int) = "ams/$id"
        fun tray(moduleId: Int, trayId: Int) = "${module(moduleId)}/tray/$trayId"
        fun external(id: Int) = "external/$id"
    }
}
