package cz.marsian.bambutv.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import cz.marsian.bambutv.AppBackground
import cz.marsian.bambutv.AppMuted
import cz.marsian.bambutv.AppSurface
import cz.marsian.bambutv.AppText
import cz.marsian.bambutv.AppWarning
import cz.marsian.bambutv.BambuGreen
import cz.marsian.bambutv.data.camera.CameraSessionState
import cz.marsian.bambutv.data.printer.MqttPhase
import cz.marsian.bambutv.data.session.PrinterSessionCoordinator
import cz.marsian.bambutv.data.session.PrinterSetup
import cz.marsian.bambutv.data.session.PrinterSessionOwnerState
import cz.marsian.bambutv.data.session.TelemetrySourceMode
import cz.marsian.bambutv.presentation.camera.CameraPreview
import cz.marsian.bambutv.presentation.camera.CameraProofScreen
import cz.marsian.bambutv.presentation.camera.cameraStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal enum class MonitoringScreen {
    DASHBOARD, CAMERA, DIAGNOSTICS;

    fun back() = DASHBOARD
}

@Composable
internal fun MonitoringApp(coordinator: PrinterSessionCoordinator, setup: PrinterSetup) {
    var screen by rememberSaveable { mutableStateOf(MonitoringScreen.DASHBOARD) }
    var dashboardFocus by rememberSaveable { mutableStateOf(MonitoringScreen.CAMERA) }
    var showOverlay by rememberSaveable { mutableStateOf(true) }
    val owner by coordinator.state.collectAsState()
    val mqtt by coordinator.mqttState.collectAsState()
    val camera by coordinator.cameraState.collectAsState()
    val visibleMqtt = mqtt.forOwner(owner)
    val dashboard = visibleMqtt.dashboard(Instant.now())

    BackHandler(enabled = screen != MonitoringScreen.DASHBOARD) { screen = screen.back() }

    when (screen) {
        MonitoringScreen.DASHBOARD -> DashboardScreen(
            dashboard, owner, camera, visibleMqtt.phase, dashboardFocus,
            open = { destination ->
                dashboardFocus = destination
                screen = destination
            },
            toggleSimulator = {
                if (owner.simulationActive) coordinator.stopSimulator() else coordinator.startSimulator()
            },
        )
        MonitoringScreen.CAMERA -> FullCameraScreen(camera, owner, dashboard, showOverlay) {
            showOverlay = !showOverlay
        }
        MonitoringScreen.DIAGNOSTICS -> CameraProofScreen(coordinator, setup) { screen = screen.back() }
    }
}

private val PrinterSessionOwnerState.isSimulation: Boolean
    get() = sourceMode == TelemetrySourceMode.SIMULATED

private val PrinterSessionOwnerState.simulationActive: Boolean
    get() = isSimulation && mqttDesired

@Composable
private fun DashboardScreen(
    state: DashboardState,
    owner: PrinterSessionOwnerState,
    camera: CameraSessionState,
    mqttPhase: MqttPhase,
    returnFocus: MonitoringScreen,
    open: (MonitoringScreen) -> Unit,
    toggleSimulator: () -> Unit,
) {
    val cameraFocus = remember { FocusRequester() }
    val diagnosticsFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        (if (returnFocus == MonitoringScreen.DIAGNOSTICS) diagnosticsFocus else cameraFocus).requestFocus()
    }
    Column(
        Modifier.fillMaxSize().background(AppBackground).padding(horizontal = 32.dp, vertical = 23.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("BambuTV", style = MaterialTheme.typography.headlineMedium, color = AppText)
            if (owner.isSimulation) SimulationLabel(owner)
            Text(
                "MQTT · ${mqttPhase.summary()}    |    ${cameraStatus(camera, owner)}",
                color = AppMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            CameraPreview(camera, owner, Modifier.weight(1.7f).fillMaxHeight().clip(RoundedCornerShape(16.dp)))
            Column(
                Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(16.dp))
                    .background(AppSurface).padding(horizontal = 19.dp, vertical = 13.dp),
                verticalArrangement = Arrangement.SpaceEvenly,
            ) {
                Text(state.printer.takeUnless { it == "—" } ?: "Printer state unavailable",
                    color = AppText, style = MaterialTheme.typography.titleLarge)
                Text(state.progress, color = if (state.progressFresh) BambuGreen else AppMuted,
                    style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.SemiBold))
                ProgressTrack(state)
                Reading("Remaining", state.remaining)
                Reading("Estimated finish", state.completion?.let(::finishTime) ?: "—")
                Reading("Layer", state.layers)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf("Nozzle" to state.nozzle, "Bed" to state.bed, "AMS" to state.ams).forEach { (label, value) ->
                Box(Modifier.weight(1f).background(AppSurface, RoundedCornerShape(12.dp)).padding(12.dp)) {
                    Reading(label, value)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Button(onClick = { open(MonitoringScreen.CAMERA) }, modifier = Modifier.focusRequester(cameraFocus)) {
                Text("Full-screen camera")
            }
            Button(onClick = { open(MonitoringScreen.DIAGNOSTICS) }, modifier = Modifier.focusRequester(diagnosticsFocus)) {
                Text("Setup & diagnostics")
            }
            Button(onClick = toggleSimulator) {
                Text(if (owner.simulationActive) "Stop simulation" else "Start simulation")
            }
        }
    }
}

@Composable
private fun ProgressTrack(state: DashboardState) {
    val percentage = state.progressPercent
    Box(
        Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)).background(AppBackground)
            .semantics {
                if (percentage != null) progressBarRangeInfo = ProgressBarRangeInfo(percentage.toFloat(), 0f..100f)
            },
    ) {
        if (percentage != null) {
            Box(Modifier.fillMaxWidth(percentage / 100f).fillMaxHeight()
                .background(if (state.progressFresh) BambuGreen else AppMuted))
        }
    }
}

@Composable
private fun Reading(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(label, color = AppMuted, style = MaterialTheme.typography.bodyMedium)
        Text(value, color = AppText, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun FullCameraScreen(
    camera: CameraSessionState,
    owner: PrinterSessionOwnerState,
    state: DashboardState,
    showOverlay: Boolean,
    toggleOverlay: () -> Unit,
) {
    val overlayFocus = remember { FocusRequester() }
    var overlayFocused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { overlayFocus.requestFocus() }
    Box(Modifier.fillMaxSize()) {
        CameraPreview(camera, owner, Modifier.fillMaxSize())
        if (owner.isSimulation) {
            Box(Modifier.align(Alignment.TopEnd).padding(horizontal = 32.dp, vertical = 22.dp)) {
                SimulationLabel(owner)
            }
        }
        if (showOverlay) {
            Row(
                Modifier.align(Alignment.BottomStart).padding(28.dp)
                    .background(AppBackground.copy(alpha = .94f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(state.printer, color = AppText, style = MaterialTheme.typography.titleMedium)
                Text(state.progress, color = AppText, style = MaterialTheme.typography.titleMedium)
                Text("Remaining  ${state.remaining}", color = AppText, style = MaterialTheme.typography.titleMedium)
            }
        }
        Button(
            onClick = toggleOverlay,
            modifier = Modifier.align(Alignment.BottomEnd).padding(28.dp)
                .focusRequester(overlayFocus).onFocusChanged { overlayFocused = it.isFocused },
            colors = ButtonDefaults.colors(
                containerColor = if (overlayFocused) BambuGreen else AppSurface,
                contentColor = if (overlayFocused) AppBackground else AppText,
                focusedContainerColor = BambuGreen,
                focusedContentColor = AppBackground,
            ),
        ) {
            Text(if (showOverlay) "Hide telemetry" else "Show telemetry")
        }
    }
}

@Composable
private fun SimulationLabel(owner: PrinterSessionOwnerState) {
    Text(
        if (owner.mqttDesired) "SIMULATED · ${owner.simulatorScenario.label}" else "SIMULATED · Stopped",
        modifier = Modifier.background(AppBackground, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 5.dp),
        color = AppWarning,
        style = MaterialTheme.typography.labelLarge,
    )
}

private fun finishTime(instant: Instant): String =
    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(instant)

private fun MqttPhase.summary(): String = when (this) {
    MqttPhase.DISCONNECTED -> "Disconnected"
    MqttPhase.CONNECTING -> "Connecting"
    MqttPhase.SUBSCRIBING -> "Subscribing"
    MqttPhase.WAITING_FOR_DATA -> "Awaiting data"
    MqttPhase.LIVE -> "Live"
    MqttPhase.STALE -> "Stale"
    MqttPhase.RECONNECTING -> "Reconnecting"
    MqttPhase.FAILED -> "Failed"
    MqttPhase.SIMULATED -> "Simulated"
}
