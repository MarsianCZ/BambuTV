package cz.marsian.bambutv.data.printer

internal enum class SimulatorScenario(val label: String) {
    PRINTING("Printing"),
    IDLE("Idle"),
    PAUSED("Paused"),
    COMPLETED("Completed"),
    ERROR("Printer error"),
    UNKNOWN("Unknown printer state"),
    MISSING("Missing telemetry"),
    STALE("Stale telemetry"),
    MQTT_FAILURE("MQTT failure"),
    CAMERA_UNAVAILABLE("Camera unavailable"),
    CAMERA_INTERRUPTED("Camera interrupted"),
    PARTIAL("Partial updates"),
    JOB_TRANSITION("Job transition");

    fun report(tick: Int): String? {
        val fields = when (this) {
            MQTT_FAILURE -> return null
            MISSING -> """"gcode_state":"RUNNING","3D":{"layer_num":118}"""
            UNKNOWN -> """"gcode_state":"FIXTURE_UNKNOWN""""
            IDLE -> """"gcode_state":"IDLE","nozzle_temper":25,"nozzle_target_temper":0,"bed_temper":24"""
            ERROR -> """"gcode_state":"FAILED","mc_percent":42"""
            COMPLETED -> """"gcode_state":"FINISH","mc_percent":100,"mc_remaining_time":0,"3D":{"layer_num":200,"total_layer_num":200}"""
            PAUSED -> """"gcode_state":"PAUSE","subtask_name":"Single-nozzle fixture","mc_percent":42,"mc_remaining_time":74,"nozzle_temper":208,"nozzle_target_temper":210,"bed_temper":55"""
            PARTIAL -> """"device":{"extruder":{"info":[{"id":1,"temp":${packed(218 + tick % 3, 220)}}]}}"""
            JOB_TRANSITION -> """"gcode_state":"PREPARE","subtask_id":"8002","subtask_name":"Calibration bracket""""
            else -> printFields(42 + (tick / 3).coerceAtMost(17), 118 + (tick / 2).coerceAtMost(35), tick)
        }
        return """{"print":{$fields}}"""
    }

    private fun printFields(progress: Int, layer: Int, tick: Int): String {
        val actual = 218 + ((tick + 1) / 2) % 3
        val target = if (tick % 12 < 6) 220 else 225
        val active = if (tick % 12 < 6) 3 else 0
        return """
            "gcode_state":"RUNNING","subtask_id":"8001",
            "subtask_name":"Modular storage organizer with reinforced corners and interchangeable drawer dividers",
            "mc_percent":$progress,"mc_remaining_time":74,"3D":{"layer_num":$layer,"total_layer_num":200},
            "nozzle_temper":${actual + 0.5},"nozzle_target_temper":$target,
            "bed_temper":60,"bed_target_temper":65,
            "device":{"extruder":{"info":[{"id":1,"temp":${packed(actual, target)}},{"id":0,"temp":40}]},
                      "nozzle":{"info":[{"id":0,"diameter":0.4},{"id":1,"diameter":0.6}]}},
            "ams":{"tray_now":"$active","tray_exist_bits":"b","ams":[{"id":"0","temp":"29.5","tray":[
                {"id":"3","tray_type":"PLA","tray_color":"EFC570FF"},
                {"id":"0","tray_type":"PETG","tray_color":"3885D8FF"},
                {"id":"1","tray_type":"PLA","tray_color":"9DCE8BFF"}]}]},
            "vir_slot":[{"id":"254","tray_type":"","tray_color":"00000000"}]
        """.trimIndent()
    }

    private fun packed(actual: Int, target: Int) = (target shl 16) or actual
}

internal fun SimulatorScenario.snapshot(
    reducer: PrinterTelemetryReducer,
    now: Long,
    tick: Int,
): MqttSessionState {
    val observed = if (this == SimulatorScenario.STALE) now - PrinterTelemetry.FRESHNESS_WINDOW_MS - 1 else now
    val hasHistory = this in setOf(SimulatorScenario.PARTIAL, SimulatorScenario.JOB_TRANSITION)
    val initial = if (hasHistory) {
        reducer.reduce(PrinterTelemetry(), checkNotNull(SimulatorScenario.PRINTING.report(0)), now - tick * 2_000L).telemetry
    } else PrinterTelemetry()
    val telemetry = if (hasHistory && tick < 3) initial
        else report(tick)?.let { reducer.reduce(initial, it, observed).telemetry } ?: initial
    return MqttSessionState(
        phase = when (this) {
            SimulatorScenario.STALE -> MqttPhase.STALE
            SimulatorScenario.MQTT_FAILURE -> MqttPhase.FAILED
            else -> MqttPhase.SIMULATED
        },
        diagnostic = "SIMULATED · $label",
        telemetry = telemetry,
        source = TelemetrySource.SIMULATOR,
        clockMillis = now,
    )
}
