package cz.marsian.bambutv.data.printer

import org.junit.Assert.*
import org.junit.Test

class ExtendedTelemetryTest {
    private val reducer = PrinterTelemetryReducer()
    private val seed = checkNotNull(javaClass.getResource("/telemetry/extended-print.json")).readText()
    private val initial = reducer.reduce(PrinterTelemetry(), seed, 100).telemetry

    private fun update(fields: String, from: PrinterTelemetry = initial): PrinterTelemetry =
        reducer.reduce(from, """{"print":{$fields}}""", 12_000).telemetry

    @Test
    fun decodesPackedTemperaturesAndJoinsMetadataById() {
        assertEquals("Synthetic fixture bracket", initial.job.name)
        assertEquals(214.7, initial.temperatures.nozzleTemperatureC)
        assertEquals(220.0, initial.temperatures.nozzleTargetC)
        assertEquals(54.6, initial.temperatures.bedTemperatureC)
        assertEquals(55.0, initial.temperatures.bedTargetC)
        assertEquals(ExtruderReadings(215.0, 220.0, 0.6), initial.temperatures.extruders[8])
        assertEquals(ExtruderReadings(37.0, 0.0, 0.4), initial.temperatures.extruders[3])
        val packedOnly = update(""""device":{"bed":{"info":{"temp":3604535}}}""")
        assertEquals(55.0, packedOnly.temperatures.bedTemperatureC)
        assertEquals(55.0, packedOnly.temperatures.bedTargetC)
    }

    @Test
    fun nestedDeltaUpdatesOnlyIdentifiedFieldsAndRetainsOtherEntries() {
        val next = update("""
            "device":{"extruder":{"info":[{"id":8,"temp":4294901970}]}},
            "ams":{"ams":[{"id":"0","tray":[{"id":"3","tray_type":"ABS"}]}]}
        """)
        assertEquals(210.0, next.temperatures.extruders[8]?.actualC)
        assertEquals(220.0, next.temperatures.extruders[8]?.targetC)
        assertEquals(initial.temperatures.extruders[3], next.temperatures.extruders[3])
        assertEquals(initial.ams.modules[0]?.trays?.get(1), next.ams.modules[0]?.trays?.get(1))
        assertEquals("ABS", next.ams.modules[0]?.trays?.get(3)?.material)
        assertEquals(0x3355CC, next.ams.modules[0]?.trays?.get(3)?.rgb)
        assertEquals(12_000L, next.observedAtMillis["extruder/8/actual"])
        assertEquals(100L, next.observedAtMillis["extruder/8/target"])
        assertEquals(100L, next.observedAtMillis["extruder/8/diameter"])
        assertEquals(100L, next.observedAtMillis["ams/0/temperature"])
        assertEquals(100L, next.observedAtMillis["ams/0/tray/3/color"])
        assertEquals(12_000L, next.observedAtMillis["ams/0/tray/3/material"])
        val session = MqttSessionState(MqttPhase.LIVE, telemetry = next, source = TelemetrySource.LIVE_PRINTER,
            connectionStartedAtMillis = 11_000, clockMillis = 12_000)
        assertTrue(session.isFieldLive("extruder/8/actual"))
        assertFalse(session.isFieldLive("extruder/8/target"))
        assertFalse(session.isFieldLive("ams/0/tray/3/color"))
        assertTrue(session.isFieldLive("ams/0/tray/3/material"))
    }

    @Test
    fun missingMetadataAndSpecialSelectorsDoNotBecomeConfirmedFilament() {
        val module = initial.ams.modules.getValue(0)
        assertEquals(28.1, module.temperatureC)
        assertEquals(true, module.trays.getValue(0).occupied)
        assertNull(module.trays.getValue(0).material)
        assertEquals(false, module.trays.getValue(2).occupied)
        assertEquals(TrayAddress(0, 3), initial.ams.activeTray)
        assertEquals(0, initial.ams.externalSlots[255]?.rgb)
        assertNull(initial.ams.externalSlots[254]?.rgb)
        for (selector in listOf("2", "4", "254", "255", "null")) {
            assertNull(update(""""ams":{"tray_now":$selector}""").ams.activeTray)
        }
        val switched = update(""""ams":{"tray_now":"1"}""")
        assertEquals(TrayAddress(0, 1), switched.ams.activeTray)
        assertNull(update(""""ams":{"ams":[{"id":5,"tray":[{"id":"3","tray_type":"PLA"}]}]}""").ams.activeTray)
        assertEquals(TrayAddress(0, 3), update(""""ams":{"ams":[]}""").ams.activeTray)
    }

    @Test
    fun malformedUpdatesPreserveValuesAndExplicitClearsRemoveThem() {
        val malformed = update("""
            "subtask_name":22,"nozzle_target_temper":-1,
            "device":{"extruder":{"info":[{"id":8,"temp":-1}]}},
            "ams":{"tray_now":"bad","ams":[{"id":0,"tray":[{"id":3,"tray_color":"123456ZZ"}]}]}
        """)
        assertEquals(initial.job.name, malformed.job.name)
        assertEquals(initial.temperatures, malformed.temperatures)
        assertEquals(initial.ams, malformed.ams)
        assertEquals(100L, malformed.observedAtMillis["ams/0/tray/3/color"])
        val cleared = update("""
            "subtask_name":" ","nozzle_target_temper":null,
            "device":{"extruder":{"info":[{"id":8,"temp":null}]}},
            "ams":{"ams":[{"id":0,"tray":[{"id":3,"tray_color":"00000000"}]}]}
        """)
        assertNull(cleared.job.name)
        assertNull(cleared.temperatures.nozzleTargetC)
        assertEquals(ExtruderReadings(nozzleDiameterMm = 0.6), cleared.temperatures.extruders[8])
        assertNull(cleared.ams.modules[0]?.trays?.get(3)?.rgb)
        val emptied = update(""""ams":{"tray_exist_bits":"3"}""")
        assertEquals(Filament(occupied = false), emptied.ams.modules[0]?.trays?.get(3))
        assertNull(emptied.ams.activeTray)
        val removed = update(""""ams":{"ams":[{"id":0,"tray":null}]}""")
        assertTrue(removed.ams.modules.getValue(0).trays.isEmpty())
        assertNull(removed.ams.activeTray)
        assertFalse(removed.observedAtMillis.containsKey("ams/0/tray/3/material"))
    }

    @Test
    fun jobTransitionsClearPreviousJobFieldsWithoutDroppingHardwareReadings() {
        val finished = update(""""gcode_state":"FINISH","mc_percent":100""")
        assertEquals("Synthetic fixture bracket", finished.job.name)
        val next = update(""""gcode_state":"RUNNING","mc_percent":3""", finished)
        assertEquals(PrintJobTelemetry(state = "RUNNING", progressPercent = 3), next.job)
        assertFalse(next.observedAtMillis.containsKey(PrinterTelemetry.JOB_NAME))
        assertEquals(initial.temperatures, next.temperatures)

        val newIdentifier = update(""""subtask_id":"802","mc_remaining_time":20""")
        assertEquals(null, newIdentifier.job.name)
        assertEquals(null, newIdentifier.job.progressPercent)
        assertEquals(20, newIdentifier.job.remainingMinutes)
        val newName = update(""""subtask_name":"Second fixture","file":"internal.gcode"""")
        assertEquals("Second fixture", newName.job.name)
        assertNull(newName.job.currentLayer)
        assertNull(update(""""gcode_state":"IDLE","subtask_name":"Old job","mc_percent":100""").job.name)
        assertNull(update(""""gcode_file":"internal.gcode"""", PrinterTelemetry()).job.name)
    }
}
