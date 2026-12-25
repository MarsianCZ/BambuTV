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
    JOB_TRANSITION("Job transition"),
    HEALTH_CLEARING("Health clearing");

    val advances: Boolean
        get() = this in setOf(PRINTING, PARTIAL, JOB_TRANSITION, HEALTH_CLEARING)

    fun report(tick: Int): String? {
        val fields = when (this) {
            MQTT_FAILURE -> return null
            MISSING -> """"gcode_state":"RUNNING","3D":{"layer_num":118}"""
            UNKNOWN -> """"gcode_state":"FIXTURE_UNKNOWN","stg_cur":987"""
            IDLE -> """"gcode_state":"IDLE","nozzle_temper":25,"nozzle_target_temper":0,"bed_temper":24"""
            ERROR -> printFields(42, 118, 0, health = HEALTH_ALERTS, state = "FAILED")
            HEALTH_CLEARING -> if (tick < 8) """"gcode_state":"PAUSE",$HEALTH_ALERTS"""
                else """"gcode_state":"RUNNING","hms":[],"print_error":0"""
            COMPLETED -> """"gcode_state":"FINISH","mc_percent":100,"mc_remaining_time":0,"3D":{"layer_num":200,"total_layer_num":200}"""
            PAUSED -> """"gcode_state":"PAUSE","subtask_name":"Single-nozzle fixture","mc_percent":42,"mc_remaining_time":74,"nozzle_temper":208,"nozzle_target_temper":210,"bed_temper":55"""
            PARTIAL -> """"device":{"extruder":{"info":[{"id":1,"temp":${packed(218 + tick % 3, 220)}}]}}"""
            JOB_TRANSITION -> when (tick) {
                2 -> """"subtask_id":"8002","mc_remaining_time":20"""
                3 -> """"gcode_state":"PREPARE","subtask_name":"Calibration bracket","stg_cur":2"""
                4 -> """"stg_cur":1"""
                5 -> """"gcode_state":"RUNNING","stg_cur":4,"mc_percent":3"""
                else -> """"stg_cur":0"""
            }
            STALE -> printFields(42, 118, 0, health = HEALTH_ALERTS)
            else -> printFields(42 + (tick / 3).coerceAtMost(17), 118 + (tick / 2).coerceAtMost(35), tick)
        }
        return """{"print":{$fields}}"""
    }

    private fun printFields(
        progress: Int,
        layer: Int,
        tick: Int,
        health: String = """"hms":[],"print_error":0""",
        state: String = "RUNNING",
    ): String {
        val actual = 218 + ((tick + 1) / 2) % 3
        val target = if (tick % 12 < 6) 220 else 225
        val active = if (tick % 12 < 6) 3 else 0
        val sport = tick % 12 >= 6
        return """
            "gcode_state":"$state","subtask_id":"8001",
            "subtask_name":"Modular storage organizer with reinforced corners and interchangeable drawer dividers",
            "mc_percent":$progress,"mc_remaining_time":74,"3D":{"layer_num":$layer,"total_layer_num":200},
            "nozzle_temper":${actual + 0.5},"nozzle_target_temper":$target,
            "bed_temper":60,"bed_target_temper":65,
            "spd_lvl":${if (sport) 3 else 2},"spd_mag":${if (sport) 124 else 100},"stg_cur":0,
            "wifi_signal":"-63dBm","cooling_fan_speed":"9","heatbreak_fan_speed":"15",
            "big_fan1_speed":"0","big_fan2_speed":"6",
            "lights_report":[{"node":"chamber_light","mode":"on"}],$health,
            "device":{"extruder":{"info":[{"id":1,"temp":${packed(actual, target)}},{"id":0,"temp":40}]},
                      "ctc":{"info":{"temp":31}},
                      "nozzle":{"info":[{"id":0,"diameter":0.4},{"id":1,"diameter":0.6}]}},
            "ams":{"tray_now":"$active","tray_exist_bits":"b","ams":[{"id":"0","temp":"29.5",
                "humidity":"2","humidity_raw":"34","dry_time":76,"tray":[
                {"id":"3","tray_type":"PLA","tray_color":"EFC570FF"},
                {"id":"0","tray_type":"PETG","tray_color":"3885D8FF"},
                {"id":"1","tray_type":"PLA","tray_color":"9DCE8BFF"}]}]},
            "vir_slot":[{"id":"254","tray_type":"","tray_color":"00000000"}]
        """.trimIndent()
    }

    private fun packed(actual: Int, target: Int) = (target shl 16) or actual
}

private const val HEALTH_ALERTS = """"hms":[{"attr":50331904,"code":65537},{"attr":117440512,"code":196615},{"attr":117440512,"code":589831}],"print_error":117473283"""
internal const val SIMULATOR_TICK_MILLIS = 2_000L

internal fun SimulatorScenario.snapshot(
    reducer: PrinterTelemetryReducer,
    now: Long,
    tick: Int,
): MqttSessionState {
    val observed = if (this == SimulatorScenario.STALE) now - PrinterTelemetry.FRESHNESS_WINDOW_MS - 1 else now
    val hasHistory = this in setOf(SimulatorScenario.PARTIAL, SimulatorScenario.JOB_TRANSITION)
    val initial = if (hasHistory) {
        reducer.reduce(PrinterTelemetry(), checkNotNull(SimulatorScenario.PRINTING.report(0)),
            now - tick * SIMULATOR_TICK_MILLIS).telemetry
    } else PrinterTelemetry()
    val telemetry = when {
        this == SimulatorScenario.JOB_TRANSITION -> (2..tick.coerceAtMost(6)).fold(initial) { prior, step ->
            reducer.reduce(prior, checkNotNull(report(step)), now - (tick - step) * SIMULATOR_TICK_MILLIS).telemetry
        }
        this == SimulatorScenario.PARTIAL && tick < 3 -> initial
        else -> report(tick)?.let { reducer.reduce(initial, it, observed).telemetry } ?: initial
    }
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
