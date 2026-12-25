package cz.marsian.bambutv.data.printer

internal data class PrintJobTelemetry(
    val state: String? = null,
    val progressPercent: Int? = null,
    val remainingMinutes: Int? = null,
    val currentLayer: Int? = null,
    val totalLayers: Int? = null,
    val name: String? = null,
    internal val identifiers: Map<String, String> = emptyMap(),
    val stage: PrintStage? = null,
    val speedPreset: PrintSpeedPreset? = null,
    val speedPercent: Int? = null,
)

internal enum class PrintPhase { HEATING, CALIBRATION, FILAMENT_CHANGE }
internal data class PrintStage(val code: Int, val phase: PrintPhase?)
internal enum class PrintSpeedPreset { SILENT, STANDARD, SPORT, LUDICROUS, UNKNOWN }

internal enum class HealthSeverity { FATAL, SERIOUS, WARNING, INFO, UNKNOWN }

internal data class PrinterCondition(
    val code: String,
    val severity: HealthSeverity = HealthSeverity.UNKNOWN,
    val description: String? = null,
    val requiresIntervention: Boolean = false,
)

internal data class PrinterHealth(
    val hms: List<PrinterCondition>? = null,
    // Null means that no usable report for this channel is available.
    val printErrors: List<PrinterCondition>? = null,
)

internal enum class Fan { PART_COOLING, HEATBREAK, AUXILIARY, CHAMBER }
internal enum class Light { CHAMBER, SECOND_CHAMBER, WORK }
internal enum class LightMode { ON, OFF, FLASHING, UNKNOWN }

internal data class OperationalTelemetry(
    val wifiDbm: Int? = null,
    val chamberTemperatureC: Double? = null,
    val fans: Map<Fan, Int> = emptyMap(),
    val lights: Map<Light, LightMode> = emptyMap(),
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
    val humidityIndex: Int? = null,
    val relativeHumidityPercent: Int? = null,
    val remainingDryingMinutes: Int? = null,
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
    val health: PrinterHealth = PrinterHealth(),
    val operational: OperationalTelemetry = OperationalTelemetry(),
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
        const val JOB_IDENTITY = "jobIdentity"
        const val STAGE = "stage"
        const val SPEED_PRESET = "speedPreset"
        const val SPEED_PERCENT = "speedPercent"
        const val HMS = "hms"
        const val PRINT_ERRORS = "printErrors"
        const val WIFI = "wifi"
        const val CHAMBER = "chamber"
        fun fan(fan: Fan) = "fan/${fan.name}"
        fun light(light: Light) = "light/${light.name}"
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
