package cz.marsian.bambutv.data.printer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrinterTelemetryReducerTest {
    private val reducer = PrinterTelemetryReducer()

    @Test
    fun mapsObservedPrintFieldsAndThreeDLayerFields() {
        val result = reducer.reduce(
            PrinterTelemetry(),
            """{"print":{"gcode_state":"RUNNING","mc_percent":62,"mc_remaining_time":84,"layer_num":10,"total_layer_num":11,"3D":{"layer_num":124,"total_layer_num":200},"nozzle_temper":218.5,"bed_temper":"60","ams":{"ams":[{"id":"0"},{"id":"2"}]}}}""",
            1_000,
        )

        assertEquals("RUNNING", result.telemetry.job.state)
        assertEquals(62, result.telemetry.job.progressPercent)
        assertEquals(84, result.telemetry.job.remainingMinutes)
        assertEquals(124, result.telemetry.job.currentLayer)
        assertEquals(200, result.telemetry.job.totalLayers)
        assertEquals(218.5, result.telemetry.temperatures.nozzleTemperatureC!!, 0.0)
        assertEquals(60.0, result.telemetry.temperatures.bedTemperatureC!!, 0.0)
        assertEquals(setOf(0, 2), result.telemetry.ams.modules.keys)
        assertEquals(setOf("state", "progress", "remaining", "layer", "totalLayers", "nozzle", "bed", "ams/0", "ams/2"), result.updatedFields)
    }

    @Test
    fun partialReportPreservesOmittedValuesAndOnlyRefreshesReportedFields() {
        val initial = reducer.reduce(PrinterTelemetry(), """{"print":{"mc_percent":50,"bed_temper":60}}""", 1_000).telemetry
        val partial = reducer.reduce(initial, """{"print":{"bed_temper":61}}""", 5_000)

        assertEquals(50, partial.telemetry.job.progressPercent)
        assertEquals(61.0, partial.telemetry.temperatures.bedTemperatureC!!, 0.0)
        assertEquals(1_000L, partial.telemetry.observedAtMillis["progress"])
        assertEquals(5_000L, partial.telemetry.observedAtMillis["bed"])
        assertEquals(setOf("bed"), partial.updatedFields)
    }

    @Test
    fun explicitNullClearsFieldWhileMalformedValuePreservesLastGoodValue() {
        val initial = reducer.reduce(PrinterTelemetry(), """{"print":{"mc_percent":50,"nozzle_temper":210}}""", 1_000).telemetry
        val update = reducer.reduce(
            initial,
            """{"print":{"mc_percent":null,"nozzle_temper":"hot","bed_temper":999}}""",
            2_000,
        )

        assertEquals(null, update.telemetry.job.progressPercent)
        assertEquals(210.0, update.telemetry.temperatures.nozzleTemperatureC!!, 0.0)
        assertEquals(null, update.telemetry.temperatures.bedTemperatureC)
        assertEquals(setOf("progress"), update.updatedFields)
    }

    @Test
    fun malformedJsonAndUnrelatedReportsDoNotRefreshTelemetry() {
        val initial = reducer.reduce(PrinterTelemetry(), """{"print":{"mc_percent":50}}""", 1_000).telemetry
        val malformed = reducer.reduce(initial, "{", 2_000)
        val unrelated = reducer.reduce(initial, """{"liveview":{"status":"on"},"system":{"wifi":true}}""", 3_000)

        assertEquals(initial, malformed.telemetry)
        assertTrue(malformed.updatedFields.isEmpty())
        assertEquals(initial, unrelated.telemetry)
        assertTrue(unrelated.updatedFields.isEmpty())
        assertEquals(1_000L, unrelated.telemetry.observedAtMillis["progress"])
    }

    @Test
    fun malformedFieldsDoNotEraseGoodValuesAndNullAmsArrayClearsModules() {
        val initial = reducer.reduce(PrinterTelemetry(), """{"print":{"layer_num":10,"ams":{"ams":[{"id":"0"}]}}}""", 1_000).telemetry
        val update = reducer.reduce(
            initial,
            """{"print":{"layer_num":"unknown","ams":{"ams":null}}}""",
            2_000,
        )

        assertEquals(10, update.telemetry.job.currentLayer)
        assertTrue(update.telemetry.ams.modules.isEmpty())
        assertEquals(setOf("ams/0", "activeTray"), update.updatedFields)
    }

    @Test
    fun oldValuesStayStaleAcrossReconnectUntilThoseFieldsRefresh() {
        val telemetry = reducer.reduce(PrinterTelemetry(), """{"print":{"mc_percent":50,"bed_temper":60}}""", 100).telemetry
        val reconnecting = MqttSessionState(
            phase = MqttPhase.LIVE,
            telemetry = telemetry,
            source = TelemetrySource.LIVE_PRINTER,
            connectionStartedAtMillis = 200,
            clockMillis = 300,
        )
        assertFalse(reconnecting.isFieldLive("progress"))
        assertFalse(reconnecting.isFieldLive("bed"))

        val refreshed = reducer.reduce(telemetry, """{"print":{"bed_temper":61}}""", 250).telemetry
        val live = reconnecting.copy(telemetry = refreshed, clockMillis = 300)
        assertFalse(live.isFieldLive("progress"))
        assertTrue(live.isFieldLive("bed"))
    }

    @Test
    fun unrelatedUpdatesDoNotKeepAFieldFresh() {
        val telemetry = reducer.reduce(PrinterTelemetry(), """{"print":{"mc_percent":50}}""", 100).telemetry
        val unrelated = reducer.reduce(telemetry, """{"print":{"fan_gear":1}}""", 20_000).telemetry
        val state = MqttSessionState(
            phase = MqttPhase.STALE,
            telemetry = unrelated,
            source = TelemetrySource.LIVE_PRINTER,
            connectionStartedAtMillis = 50,
            clockMillis = 20_000,
        )
        assertFalse(state.isFieldLive("progress"))
        assertEquals(100L, unrelated.observedAtMillis["progress"])
    }

    @Test
    fun compositeLayerReadingTracksCurrentAndTotalFreshnessIndependently() {
        val telemetry = reducer.reduce(
            PrinterTelemetry(),
            """{"print":{"3D":{"layer_num":10,"total_layer_num":200}}}""",
            100,
        ).telemetry
        val currentOnlyRefresh = reducer.reduce(telemetry, """{"print":{"3D":{"layer_num":11}}}""", 19_900).telemetry
        val state = MqttSessionState(
            phase = MqttPhase.LIVE,
            telemetry = currentOnlyRefresh,
            source = TelemetrySource.LIVE_PRINTER,
            connectionStartedAtMillis = 50,
            clockMillis = 20_000,
        )

        assertTrue(state.isFieldLive("layer"))
        assertFalse(state.isFieldLive("totalLayers"))
    }

    @Test
    fun sourceSwitchClearsTelemetryAndStoppedSimulatorKeepsSimulatorProvenance() {
        val real = reducer.reduce(PrinterTelemetry(), """{"print":{"mc_percent":62}}""", 1_000).telemetry
        val live = MqttSessionState(
            phase = MqttPhase.LIVE,
            telemetry = real,
            source = TelemetrySource.LIVE_PRINTER,
            sourceIdentity = "TVTEST123",
        )
        val simulation = live.selectSource(TelemetrySource.SIMULATOR).copy(phase = MqttPhase.SIMULATED)
        val simulatedPartial = reducer.reduce(simulation.telemetry, """{"print":{"bed_temper":60}}""", 2_000).telemetry
        val stopped = simulation.copy(
            phase = MqttPhase.DISCONNECTED,
            telemetry = simulatedPartial,
            source = TelemetrySource.SIMULATOR,
        )
        val switchedBackToLive = stopped.selectSource(TelemetrySource.LIVE_PRINTER, "TVTEST123")

        assertTrue(simulation.telemetry.observedAtMillis.isEmpty())
        assertEquals(null, simulation.telemetry.job.progressPercent)
        assertEquals(TelemetrySource.SIMULATOR, stopped.source)
        assertEquals(60.0, stopped.telemetry.temperatures.bedTemperatureC!!, 0.0)
        assertTrue(switchedBackToLive.telemetry.observedAtMillis.isEmpty())
        assertEquals(TelemetrySource.LIVE_PRINTER, switchedBackToLive.source)
    }

    @Test
    fun changingPrinterSerialClearsLiveLastKnownSnapshot() {
        val telemetry = reducer.reduce(PrinterTelemetry(), """{"print":{"mc_percent":62}}""", 1_000).telemetry
        val currentPrinter = MqttSessionState(
            phase = MqttPhase.DISCONNECTED,
            telemetry = telemetry,
            source = TelemetrySource.LIVE_PRINTER,
            sourceIdentity = "TVTEST123",
        )

        val samePrinter = currentPrinter.selectSource(TelemetrySource.LIVE_PRINTER, "TVTEST123")
        val differentPrinter = currentPrinter.selectSource(TelemetrySource.LIVE_PRINTER, "TVTEST456")

        assertEquals(telemetry, samePrinter.telemetry)
        assertTrue(differentPrinter.telemetry.observedAtMillis.isEmpty())
        assertEquals("TVTEST456", differentPrinter.sourceIdentity)
    }
}
