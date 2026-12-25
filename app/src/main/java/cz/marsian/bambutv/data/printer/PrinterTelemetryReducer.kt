package cz.marsian.bambutv.data.printer

import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.ACTIVE_TRAY
import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.BED
import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.BED_TARGET
import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.JOB_NAME
import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.LAYER
import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.NOZZLE
import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.NOZZLE_TARGET
import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.PROGRESS
import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.REMAINING
import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.STATE
import cz.marsian.bambutv.data.printer.PrinterTelemetry.Companion.TOTAL_LAYERS
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

internal data class TelemetryReduction(
    val telemetry: PrinterTelemetry,
    val updatedFields: Set<String>,
)

/** Reduces report deltas. Only an explicit clear discards a previously identified entry. */
internal class PrinterTelemetryReducer(private val json: Json = Json) {
    fun reduce(current: PrinterTelemetry, payload: String, nowMillis: Long): TelemetryReduction {
        val root = runCatching { json.parseToJsonElement(payload) }.getOrNull() as? JsonObject
        val print = root?.obj("print") ?: return TelemetryReduction(current, emptySet())
        return ReportUpdate(current, nowMillis).reduce(print)
    }

    private class ReportUpdate(private val current: PrinterTelemetry, private val now: Long) {
        private val timestamps = current.observedAtMillis.toMutableMap()
        private val updated = mutableSetOf<String>()

        fun reduce(print: JsonObject): TelemetryReduction {
            val job = job(print)
            val device = print.obj("device")
            val temperatures = temperatures(print, device)
            val ams = ams(print)
            val health = PrinterHealth(
                hms = read(PrinterTelemetry.HMS, print["hms"], current.health.hms, ::hmsConditions),
                printErrors = read(PrinterTelemetry.PRINT_ERRORS, print["print_error"],
                    current.health.printErrors, ::printConditions),
            )
            val operational = operational(print, device)
            return TelemetryReduction(PrinterTelemetry(job, temperatures, ams, timestamps.toMap(), health, operational),
                updated.toSet())
        }

        private fun job(print: JsonObject): PrintJobTelemetry {
            val previous = current.job
            val oldState = previous.state?.uppercase(Locale.ROOT)
            val stateValue = print["gcode_state"]
            val newState = nonBlankText(stateValue)?.uppercase(Locale.ROOT)
            val nameValue = print["subtask_name"]
            val name = nonBlankText(nameValue)
            val reportedIds = listOf("subtask_id", "task_id", "job_id", "lan_task_id")
                .mapNotNull { key -> nonBlankText(print[key])?.takeUnless { it.all { c -> c == '0' } }?.let { key to it } }
                .toMap()
            val oldJobEnded = oldState in setOf("IDLE", "FINISH", "FAILED", "ERROR")
            val starting = (newState in setOf("RUNNING", "PREPARE", "PAUSE", "PAUSED") && oldJobEnded) ||
                (newState == "PREPARE" && oldState in setOf("RUNNING", "PAUSE", "PAUSED"))
            val nameChanged = name != null && previous.name != name &&
                (previous.name != null || (oldJobEnded && stateValue == null))
            val idChanged = reportedIds.any { (key, value) -> previous.identifiers[key]?.let { it != value } == true }
            val firstIdAfterEnd = oldJobEnded && stateValue == null && previous.identifiers.isEmpty() &&
                reportedIds.isNotEmpty()
            // A progress-only delta after completion can be the first report of the next job.
            // Drop the prior association while waiting for the job state and metadata.
            val progress = integer(print["mc_percent"], 0..100)
            val remaining = nonnegative(print["mc_remaining_time"])
            val pending = oldState in setOf("IDLE", "FINISH") && stateValue == null &&
                ((progress != null && progress < 100 && progress != previous.progressPercent) ||
                    (remaining != null && remaining > 0 && remaining != previous.remainingMinutes))
            val newJob = starting || newState == "IDLE" || nameChanged || idChanged || firstIdAfterEnd || pending
            val base = if (newJob) {
                listOf(STATE, JOB_NAME, PrinterTelemetry.JOB_IDENTITY, PROGRESS, REMAINING, LAYER, TOTAL_LAYERS,
                    PrinterTelemetry.STAGE).forEach {
                    if (timestamps.remove(it) != null) updated += it
                }
                PrintJobTelemetry()
            } else previous
            val state = read(STATE, stateValue, base.state, ::nonBlankText)
            val layers = print.obj("3D")
            val identifiers = base.identifiers.filterKeys { key ->
                print[key] != JsonNull && text(print[key])?.let { it.isBlank() || it.all { c -> c == '0' } } != true
            } + reportedIds
            if (reportedIds.isNotEmpty()) mark(PrinterTelemetry.JOB_IDENTITY)
            else if (identifiers != base.identifiers) {
                timestamps.remove(PrinterTelemetry.JOB_IDENTITY)
                updated += PrinterTelemetry.JOB_IDENTITY
            }
            val speedPreset = read(PrinterTelemetry.SPEED_PRESET, print["spd_lvl"], previous.speedPreset) {
                integer(it, 1..255)?.let { level -> PrintSpeedPreset.entries.getOrNull(level - 1) ?: PrintSpeedPreset.UNKNOWN }
            }
            val speedPercent = read(PrinterTelemetry.SPEED_PERCENT, print["spd_mag"], previous.speedPercent) {
                integer(it, 1..200)
            }
            if (newState == "IDLE") return PrintJobTelemetry(state = state, identifiers = identifiers,
                speedPreset = speedPreset, speedPercent = speedPercent)
            return PrintJobTelemetry(
                state = state,
                progressPercent = read(PROGRESS, print["mc_percent"], base.progressPercent) { integer(it, 0..100) },
                remainingMinutes = read(REMAINING, print["mc_remaining_time"], base.remainingMinutes, ::nonnegative),
                currentLayer = read(LAYER, layers?.get("layer_num") ?: print["layer_num"], base.currentLayer, ::nonnegative),
                totalLayers = read(TOTAL_LAYERS, layers?.get("total_layer_num") ?: print["total_layer_num"], base.totalLayers, ::nonnegative),
                name = read(JOB_NAME, blankAsNull(nameValue), base.name, ::nonBlankText),
                identifiers = identifiers,
                stage = read(PrinterTelemetry.STAGE, print["stg_cur"], base.stage, ::printStage),
                speedPreset = speedPreset,
                speedPercent = speedPercent,
            )
        }

        private fun operational(print: JsonObject, device: JsonObject?): OperationalTelemetry {
            val previous = current.operational
            val fans = FAN_FIELDS.mapNotNull { (fan, field) ->
                read(PrinterTelemetry.fan(fan), print[field], previous.fans[fan]) { integer(it, 0..15) }
                    ?.let { fan to it }
            }.toMap()
            val lightReport = print["lights_report"]
            val lightModes = (lightReport as? JsonArray).orEmpty().mapNotNull { item ->
                val entry = item as? JsonObject ?: return@mapNotNull null
                val node = text(entry["node"]) ?: return@mapNotNull null
                entry["mode"]?.let { node to it }
            }.toMap()
            val lights = LIGHT_NODES.mapNotNull { (light, node) ->
                val value = if (lightReport == JsonNull) JsonNull else lightModes[node]
                read(PrinterTelemetry.light(light), value, previous.lights[light]) {
                    when (nonBlankText(it)) {
                        null -> null
                        "on" -> LightMode.ON
                        "off" -> LightMode.OFF
                        "flashing" -> LightMode.FLASHING
                        else -> LightMode.UNKNOWN
                    }
                }?.let { light to it }
            }.toMap()
            return OperationalTelemetry(
                wifiDbm = read(PrinterTelemetry.WIFI, print["wifi_signal"], previous.wifiDbm) {
                    text(it)?.let { signal -> WIFI_SIGNAL.matchEntire(signal)?.groupValues?.get(1)?.toIntOrNull() }
                },
                chamberTemperatureC = read(PrinterTelemetry.CHAMBER, device?.obj("ctc")?.obj("info")?.get("temp"),
                    previous.chamberTemperatureC) { packedTemperature(it, 0)?.takeIf { c -> c <= 100 } },
                fans = fans,
                lights = lights,
            )
        }

        private fun temperatures(print: JsonObject, device: JsonObject?): TemperatureReadings {
            val previous = current.temperatures
            val packedBed = device?.obj("bed")?.obj("info")?.get("temp")
            val bed = if ("bed_temper" in print) read(BED, print["bed_temper"], previous.bedTemperatureC, ::temperature)
                else read(BED, packedBed, previous.bedTemperatureC) { packedTemperature(it, 0) }
            val bedTarget = if ("bed_target_temper" in print) {
                read(BED_TARGET, print["bed_target_temper"], previous.bedTargetC, ::targetTemperature)
            } else read(BED_TARGET, packedBed, previous.bedTargetC) { packedTemperature(it, 16) }

            val extruders = previous.extruders.toMutableMap()
            val readings = device?.obj("extruder")?.get("info")
            val nozzles = device?.obj("nozzle")?.get("info")
            if (readings == JsonNull || nozzles == JsonNull) {
                for ((id, old) in extruders.toMap()) {
                    val key = PrinterTelemetry.extruder(id)
                    extruders[id] = old.copy(
                        actualC = if (readings == JsonNull) read("$key/actual", JsonNull, old.actualC, ::temperature) else old.actualC,
                        targetC = if (readings == JsonNull) read("$key/target", JsonNull, old.targetC, ::targetTemperature) else old.targetC,
                        nozzleDiameterMm = if (nozzles == JsonNull) read("$key/diameter", JsonNull, old.nozzleDiameterMm, ::diameter) else old.nozzleDiameterMm,
                    )
                }
            }
            for ((id, entry) in entries(readings)) {
                val key = PrinterTelemetry.extruder(id)
                mark(key)
                val old = extruders[id] ?: ExtruderReadings()
                extruders[id] = old.copy(
                    actualC = read("$key/actual", entry["temp"], old.actualC) { packedTemperature(it, 0) },
                    targetC = read("$key/target", entry["temp"], old.targetC) { packedTemperature(it, 16) },
                )
            }
            for ((id, entry) in entries(nozzles)) {
                val key = PrinterTelemetry.extruder(id)
                mark(key)
                val old = extruders[id] ?: ExtruderReadings()
                extruders[id] = old.copy(nozzleDiameterMm = read("$key/diameter", entry["diameter"], old.nozzleDiameterMm, ::diameter))
            }
            return TemperatureReadings(
                nozzleTemperatureC = read(NOZZLE, print["nozzle_temper"], previous.nozzleTemperatureC, ::temperature),
                nozzleTargetC = read(NOZZLE_TARGET, print["nozzle_target_temper"], previous.nozzleTargetC, ::targetTemperature),
                bedTemperatureC = bed,
                bedTargetC = bedTarget,
                extruders = extruders.toMap(),
            )
        }

        private fun ams(print: JsonObject): AmsTelemetry {
            val previous = current.ams
            val report = print.obj("ams")
            val modules = previous.modules.toMutableMap()
            val moduleEntries = report?.get("ams")
            val modulesCleared = print["ams"] == JsonNull || moduleEntries == JsonNull
            if (modulesCleared) {
                clearScope("ams/")
                modules.clear()
            }
            for ((id, entry) in entries(moduleEntries)) {
                val key = PrinterTelemetry.module(id)
                mark(key)
                val old = modules[id] ?: AmsModule()
                val trays = old.trays.toMutableMap()
                if (entry["tray"] == JsonNull) {
                    clearScope("$key/tray/")
                    trays.clear()
                }
                for ((trayId, slot) in entries(entry["tray"])) {
                    val trayKey = PrinterTelemetry.tray(id, trayId)
                    mark(trayKey)
                    trays[trayId] = filament(slot, trayKey, trays[trayId] ?: Filament())
                }
                modules[id] = AmsModule(
                    temperatureC = read("$key/temperature", entry["temp"], old.temperatureC) { number(it, 0.0..100.0) },
                    trays = trays.toMap(),
                    humidityIndex = read("$key/humidityIndex", entry["humidity"], old.humidityIndex) {
                        integer(it, 1..5)
                    },
                    relativeHumidityPercent = read("$key/humidity", entry["humidity_raw"], old.relativeHumidityPercent) {
                        integer(it, 1..100)
                    },
                    remainingDryingMinutes = read("$key/drying", entry["dry_time"], old.remainingDryingMinutes, ::nonnegative),
                )
            }
            val bits = text(report?.get("tray_exist_bits"))?.toUIntOrNull(16)
            val first = modules[0]
            // Only the low nibble for the observed single four-tray module is established.
            if (modules.size == 1 && first != null && bits != null && bits <= 0xfu) {
                val trays = first.trays.toMutableMap()
                for (id in 0..3) {
                    val key = PrinterTelemetry.tray(0, id)
                    val occupied = bits and (1u shl id) != 0u
                    mark("$key/occupied")
                    val old = trays[id] ?: Filament()
                    if (!occupied) {
                        clearScope("$key/material")
                        clearScope("$key/color")
                        trays[id] = Filament(occupied = false)
                    } else trays[id] = old.copy(occupied = true)
                }
                modules[0] = first.copy(trays = trays.toMap())
            }

            val selector = report?.get("tray_now")
            val selected = when {
                modulesCleared || moduleEntriesContainsTrayClear(moduleEntries) || selector == JsonNull ->
                    read(ACTIVE_TRAY, JsonNull, previous.selectedTray) { null }
                else -> {
                    val id = integer(selector, 0..255)
                    if (id == null) previous.selectedTray else {
                        mark(ACTIVE_TRAY)
                        // 255 can coexist with virtual-slot metadata. Never resolve it to a spool.
                        id.takeIf { it in 0..3 }?.let { TrayAddress(0, it) }
                    }
                }
            }
            val external = previous.externalSlots.toMutableMap()
            if (print["vir_slot"] == JsonNull) {
                clearScope("external/")
                external.clear()
            }
            for ((id, slot) in entries(print["vir_slot"])) {
                val key = PrinterTelemetry.external(id)
                mark(key)
                external[id] = filament(slot, key, external[id] ?: Filament())
            }
            return AmsTelemetry(modules.toMap(), external.toMap(), selected)
        }

        private fun moduleEntriesContainsTrayClear(element: JsonElement?): Boolean =
            entries(element).any { (id, entry) -> id == 0 && entry["tray"] == JsonNull }

        private fun filament(entry: JsonObject, key: String, old: Filament) = old.copy(
            material = read("$key/material", blankAsNull(entry["tray_type"]), old.material, ::nonBlankText),
            rgb = read("$key/color", absentColorAsNull(entry["tray_color"]), old.rgb, ::rgb),
        )

        private fun mark(key: String) {
            updated += key
            timestamps[key] = now
        }

        private fun clearScope(prefix: String) {
            val keys = timestamps.keys.filter { it.startsWith(prefix) }
            timestamps.keys.removeAll(keys.toSet())
            updated.addAll(keys)
        }

        private fun <T> read(key: String, element: JsonElement?, previous: T?, decode: (JsonElement?) -> T?): T? {
            if (element == null) return previous
            val value = if (element == JsonNull) null else decode(element) ?: return previous
            mark(key)
            return value
        }
    }
}

private val WIFI_SIGNAL = Regex("""([+-]?\d{1,3})\s*dBm""", RegexOption.IGNORE_CASE)
private val FAN_FIELDS = mapOf(
    Fan.PART_COOLING to "cooling_fan_speed", Fan.HEATBREAK to "heatbreak_fan_speed",
    Fan.AUXILIARY to "big_fan1_speed", Fan.CHAMBER to "big_fan2_speed",
)
private val LIGHT_NODES = mapOf(
    Light.CHAMBER to "chamber_light", Light.SECOND_CHAMBER to "chamber_light2", Light.WORK to "work_light",
)

private fun printStage(element: JsonElement?): PrintStage? = integer(element, -1..Int.MAX_VALUE)?.let { code ->
    PrintStage(code, when (code) {
        2, 7, 49 -> PrintPhase.HEATING
        1, 3, 8, 19 -> PrintPhase.CALIBRATION
        4, 22, 24 -> PrintPhase.FILAMENT_CHANGE
        else -> null
    })
}

private fun unsignedCode(element: JsonElement?) = (element as? JsonPrimitive)?.content?.toUIntOrNull()
private fun UInt.hexCode() = toString(16).uppercase(Locale.ROOT).padStart(8, '0')

private fun hmsConditions(element: JsonElement?): List<PrinterCondition>? {
    val array = element as? JsonArray ?: return null
    return array.map { item ->
        val entry = item as? JsonObject ?: return null
        val attr = unsignedCode(entry["attr"])?.takeUnless { it == 0u } ?: return null
        val code = unsignedCode(entry["code"])?.takeUnless { it == 0u } ?: return null
        val id = (attr.hexCode() + code.hexCode()).chunked(4).joinToString("_")
        val severity = when (code shr 16) {
            1u -> HealthSeverity.FATAL
            2u -> HealthSeverity.SERIOUS
            3u -> HealthSeverity.WARNING
            4u -> HealthSeverity.INFO
            else -> HealthSeverity.UNKNOWN
        }
        PrinterCondition("HMS_$id", severity,
            description = if (id == "0300_0100_0001_0001") "Abnormal heatbed temperature" else null,
            requiresIntervention = severity == HealthSeverity.FATAL)
    }.distinctBy { it.code }
}

private fun printConditions(element: JsonElement?): List<PrinterCondition>? {
    val code = unsignedCode(element) ?: return null
    if (code == 0u) return emptyList()
    val id = code.hexCode().chunked(4).joinToString("_")
    val condition = when (id) {
        "0700_8003" -> PrinterCondition(id, description = "Could not retract filament from the extruder",
            requiresIntervention = true)
        "0300_400C" -> PrinterCondition(id, HealthSeverity.INFO, "Print canceled")
        else -> PrinterCondition(id)
    }
    return listOf(condition)
}

private fun JsonObject.obj(key: String) = this[key] as? JsonObject

private fun entries(element: JsonElement?): List<Pair<Int, JsonObject>> =
    (element as? JsonArray).orEmpty().mapNotNull { candidate ->
        val entry = candidate as? JsonObject ?: return@mapNotNull null
        nonnegative(entry["id"])?.let { it to entry }
    }

private fun text(element: JsonElement?): String? =
    (element as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()

private fun nonBlankText(element: JsonElement?) = text(element)?.takeIf { it.isNotEmpty() }

private fun blankAsNull(element: JsonElement?) = if (text(element) == "") JsonNull else element

private fun integer(element: JsonElement?, range: IntRange) =
    (element as? JsonPrimitive)?.content?.toIntOrNull()?.takeIf { it in range }

private fun nonnegative(element: JsonElement?) = integer(element, 0..Int.MAX_VALUE)
private fun number(element: JsonElement?, range: ClosedFloatingPointRange<Double>) =
    (element as? JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf { it.isFinite() && it in range }

private fun temperature(element: JsonElement?) = number(element, -20.0..350.0)
private fun targetTemperature(element: JsonElement?) = number(element, 0.0..350.0)
private fun diameter(element: JsonElement?) = number(element, 0.05..2.0)

private fun packedTemperature(element: JsonElement?, shift: Int): Double? {
    val packed = (element as? JsonPrimitive)?.content?.toUIntOrNull() ?: return null
    return ((packed shr shift) and 0xffffu).toDouble().takeIf { it in 0.0..350.0 }
}

private fun absentColorAsNull(element: JsonElement?) =
    if (text(element) in setOf("", "00000000")) JsonNull else element

private fun rgb(element: JsonElement?): Int? {
    val rgba = text(element)?.takeIf { it.length == 8 && it.all { c -> c in "0123456789abcdefABCDEF" } } ?: return null
    return rgba.take(6).toInt(16)
}
