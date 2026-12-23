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
    CAMERA_INTERRUPTED("Camera interrupted");

    fun report(tick: Int): String? {
        val fields = when (this) {
            MQTT_FAILURE -> return null
            MISSING -> """"gcode_state":"RUNNING","3D":{"layer_num":118}"""
            UNKNOWN -> """"gcode_state":"FIXTURE_UNKNOWN""""
            IDLE -> """"gcode_state":"IDLE","nozzle_temper":25,"bed_temper":24"""
            ERROR -> """"gcode_state":"FAILED","mc_percent":42"""
            COMPLETED -> """"gcode_state":"FINISH","mc_percent":100,"mc_remaining_time":0,"3D":{"layer_num":200,"total_layer_num":200}"""
            PAUSED -> printFields("PAUSE", 42, 118)
            else -> printFields("RUNNING", 42 + (tick / 3).coerceAtMost(17), 118 + (tick / 2).coerceAtMost(35))
        }
        return """{"print":{$fields}}"""
    }

    private fun printFields(state: String, progress: Int, layer: Int) =
        """"gcode_state":"$state","mc_percent":$progress,"mc_remaining_time":74,"3D":{"layer_num":$layer,"total_layer_num":200},"nozzle_temper":218.5,"bed_temper":60,"ams":{"ams":[{},{}]}"""
}

internal fun SimulatorScenario.snapshot(
    reducer: PrinterTelemetryReducer,
    now: Long,
    tick: Int,
): MqttSessionState {
    val observed = if (this == SimulatorScenario.STALE) now - PrinterTelemetry.FRESHNESS_WINDOW_MS - 1 else now
    val telemetry = report(tick)?.let { reducer.reduce(PrinterTelemetry(), it, observed).telemetry }
        ?: PrinterTelemetry()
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
