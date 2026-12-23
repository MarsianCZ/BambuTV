package cz.marsian.bambutv.data.printer

import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.AMS_COUNT
import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.BED
import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.LAYER
import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.NOZZLE
import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.PROGRESS
import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.REMAINING
import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.STATE
import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.TOTAL_LAYERS
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal data class PrintJobTelemetry(
    val state: String? = null,
    val progressPercent: Int? = null,
    val remainingMinutes: Int? = null,
    val currentLayer: Int? = null,
    val totalLayers: Int? = null,
)

internal data class TemperatureReadings(
    val nozzleTemperatureC: Double? = null,
    val bedTemperatureC: Double? = null,
)

internal data class AmsSummary(
    val reportedModuleCount: Int? = null,
)

internal data class PrinterTelemetry(
    val job: PrintJobTelemetry = PrintJobTelemetry(),
    val temperatures: TemperatureReadings = TemperatureReadings(),
    val ams: AmsSummary = AmsSummary(),
    val observedAtMillis: Map<String, Long> = emptyMap(),
) {
    val hasValues: Boolean
        get() = observedAtMillis.isNotEmpty()

    fun isLive(field: String, nowMillis: Long): Boolean =
        observedAtMillis[field]?.let { nowMillis - it <= FRESHNESS_WINDOW_MS } == true

    companion object {
        const val FRESHNESS_WINDOW_MS = 10_000L
        const val STATE = "state"
        const val PROGRESS = "progress"
        const val REMAINING = "remaining"
        const val LAYER = "layer"
        const val TOTAL_LAYERS = "totalLayers"
        const val NOZZLE = "nozzle"
        const val BED = "bed"
        const val AMS_COUNT = "amsCount"
    }
}

internal data class TelemetryReduction(
    val telemetry: PrinterTelemetry,
    val updatedFields: Set<String>,
)

/** Defensive reducer for partial Bambu report payloads. Unknown paths are ignored. */
internal class PrinterTelemetryReducer(
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = false },
) {
    fun reduce(current: PrinterTelemetry, payload: String, nowMillis: Long): TelemetryReduction {
        val root = runCatching { json.parseToJsonElement(payload) }.getOrNull() as? JsonObject
            ?: return TelemetryReduction(current, emptySet())
        val print = root["print"] as? JsonObject ?: return TelemetryReduction(current, emptySet())
        val updates = mutableMapOf<String, Any?>()

        update(print, "gcode_state", STATE, updates) { stringUpdate(it, "gcode_state") }
        update(print, "mc_percent", PROGRESS, updates) { intUpdate(it, "mc_percent", 0..100) }
        update(print, "mc_remaining_time", REMAINING, updates) {
            intUpdate(it, "mc_remaining_time", 0..Int.MAX_VALUE)
        }

        preferred(print, "3D", "layer_num", "layer_num")
            ?.let { located -> putValid(located.parent, located.key, LAYER, updates) {
                intUpdate(it, located.key, 0..Int.MAX_VALUE)
            } }
        preferred(print, "3D", "total_layer_num", "total_layer_num")
            ?.let { located -> putValid(located.parent, located.key, TOTAL_LAYERS, updates) {
                intUpdate(it, located.key, 0..Int.MAX_VALUE)
            } }

        putValid(print, "nozzle_temper", NOZZLE, updates) { doubleUpdate(it, "nozzle_temper") }
        putValid(print, "bed_temper", BED, updates) { doubleUpdate(it, "bed_temper") }

        val ams = print["ams"] as? JsonObject
        if (ams != null && ams.containsKey("ams")) {
            when (val value = ams["ams"]) {
                JsonNull -> updates[AMS_COUNT] = null
                is JsonArray -> updates[AMS_COUNT] = value.size
                else -> Unit
            }
        }

        if (updates.isEmpty()) return TelemetryReduction(current, emptySet())
        val timestamps = current.observedAtMillis.toMutableMap()
        updates.keys.forEach { timestamps[it] = nowMillis }
        val next = current.copy(
            job = current.job.copy(
                state = updates.valueOrCurrent(STATE, current.job.state),
                progressPercent = updates.valueOrCurrent(PROGRESS, current.job.progressPercent),
                remainingMinutes = updates.valueOrCurrent(REMAINING, current.job.remainingMinutes),
                currentLayer = updates.valueOrCurrent(LAYER, current.job.currentLayer),
                totalLayers = updates.valueOrCurrent(TOTAL_LAYERS, current.job.totalLayers),
            ),
            temperatures = current.temperatures.copy(
                nozzleTemperatureC = updates.valueOrCurrent(NOZZLE, current.temperatures.nozzleTemperatureC),
                bedTemperatureC = updates.valueOrCurrent(BED, current.temperatures.bedTemperatureC),
            ),
            ams = current.ams.copy(
                reportedModuleCount = updates.valueOrCurrent(AMS_COUNT, current.ams.reportedModuleCount),
            ),
            observedAtMillis = timestamps,
        )
        return TelemetryReduction(next, updates.keys)
    }

    private data class Located(val parent: JsonObject, val key: String)

    private fun update(
        obj: JsonObject,
        sourceKey: String,
        targetKey: String,
        updates: MutableMap<String, Any?>,
        parse: (JsonObject) -> Any?,
    ) {
        if (obj.containsKey(sourceKey)) putValid(obj, sourceKey, targetKey, updates, parse)
    }

    private fun putValid(
        obj: JsonObject,
        sourceKey: String,
        targetKey: String,
        updates: MutableMap<String, Any?>,
        parse: (JsonObject) -> Any?,
    ) {
        val result = parse(obj)
        if (result !== Invalid) updates[targetKey] = result
    }

    private fun preferred(print: JsonObject, nested: String, key: String, fallback: String): Located? {
        val nestedObject = print[nested] as? JsonObject
        return if (nestedObject?.containsKey(key) == true) Located(nestedObject, key)
        else if (print.containsKey(fallback)) Located(print, fallback) else null
    }

    private fun stringUpdate(obj: JsonObject, key: String): Any? {
        val value = obj[key]
        return when (value) {
            JsonNull -> null
            is JsonPrimitive -> value.content.takeIf { it.isNotBlank() } ?: Invalid
            else -> Invalid
        }
    }

    private fun intUpdate(obj: JsonObject, key: String, range: IntRange): Any? {
        val value = obj[key]
        if (value == JsonNull) return null
        val primitive = value as? JsonPrimitive ?: return Invalid
        val parsed = primitive.content.toIntOrNull() ?: return Invalid
        return parsed.takeIf { it in range } ?: Invalid
    }

    private fun doubleUpdate(obj: JsonObject, key: String): Any? {
        val value = obj[key]
        if (value == JsonNull) return null
        val parsed = (value as? JsonPrimitive)?.content?.toDoubleOrNull() ?: return Invalid
        return parsed.takeIf { it.isFinite() && it in -20.0..350.0 } ?: Invalid
    }

    private inline fun <reified T> Map<String, Any?>.valueOrCurrent(key: String, current: T?): T? =
        if (containsKey(key)) this[key] as? T else current

    private object Invalid
}
