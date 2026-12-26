package cz.marsian.bambutv.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import cz.marsian.bambutv.AppBackground
import cz.marsian.bambutv.AppMuted
import cz.marsian.bambutv.AppSurface
import cz.marsian.bambutv.AppText
import cz.marsian.bambutv.AppWarning
import cz.marsian.bambutv.AppAccent
import cz.marsian.bambutv.AppConnected
import cz.marsian.bambutv.AppError
import cz.marsian.bambutv.CinemaTheme
import cz.marsian.bambutv.FloatingMonitorState
import cz.marsian.bambutv.data.camera.CameraPhase
import cz.marsian.bambutv.R
import cz.marsian.bambutv.data.camera.CameraSessionState
import cz.marsian.bambutv.data.printer.MqttPhase
import cz.marsian.bambutv.data.session.PrinterSessionCoordinator
import cz.marsian.bambutv.data.session.PrinterSetup
import cz.marsian.bambutv.data.session.PrinterSessionOwnerState
import cz.marsian.bambutv.data.session.TelemetrySourceMode
import cz.marsian.bambutv.presentation.camera.CameraPreview
import cz.marsian.bambutv.presentation.camera.CameraProofScreen
import cz.marsian.bambutv.presentation.camera.CameraViewport
import cz.marsian.bambutv.presentation.camera.CameraZoom
import cz.marsian.bambutv.presentation.camera.SYNTHETIC_CAMERA_ASPECT_RATIO
import cz.marsian.bambutv.presentation.camera.cameraStatus
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal enum class MonitoringScreen {
    DASHBOARD, CAMERA, DIAGNOSTICS;

    fun back() = DASHBOARD
}

private enum class DashboardControl { CAMERA, DIAGNOSTICS, PIP }

@Composable
internal fun MonitoringApp(
    coordinator: PrinterSessionCoordinator,
    setup: PrinterSetup,
    theme: CinemaTheme,
    selectTheme: suspend (CinemaTheme) -> Unit,
    inPip: Boolean,
    pipAvailable: Boolean,
    enterPip: () -> Unit,
    floating: FloatingMonitorState.Status,
    toggleFloating: () -> Unit,
    explainFloatingPermission: Boolean,
    dismissFloatingPermission: () -> Unit,
    openFloatingSettings: () -> Unit,
    keepAwake: Boolean,
    toggleKeepAwake: () -> Unit,
) {
    var screen by rememberSaveable { mutableStateOf(MonitoringScreen.DASHBOARD) }
    var dashboardFocus by rememberSaveable { mutableStateOf(DashboardControl.CAMERA) }
    var showOverlay by rememberSaveable { mutableStateOf(true) }
    val owner by coordinator.state.collectAsState()
    val mqtt by coordinator.mqttState.collectAsState()
    val camera by coordinator.cameraState.collectAsState()
    val visibleMqtt = mqtt.forOwner(owner)
    val dashboard = visibleMqtt.dashboard(Instant.now())
    val monitoring = owner.mqttDesired || owner.cameraDesired
    val monitorLabel = when {
        floating.request != null -> if (floating.running) "Stop floating monitor" else "Cancel floating monitor"
        monitoring && pipAvailable -> "PiP"
        monitoring -> "Floating monitor"
        else -> null
    }

    BackHandler(enabled = !inPip && screen != MonitoringScreen.DASHBOARD) { screen = screen.back() }

    if (inPip) {
        PictureInPictureScreen(camera, owner, dashboard)
        return
    }

    when (screen) {
        MonitoringScreen.DASHBOARD -> DashboardScreen(
            dashboard, owner, camera, visibleMqtt.phase, dashboardFocus,
            open = { destination ->
                dashboardFocus = if (destination == MonitoringScreen.DIAGNOSTICS) {
                    DashboardControl.DIAGNOSTICS
                } else DashboardControl.CAMERA
                screen = destination
            },
            toggleSimulator = {
                if (owner.simulationActive) coordinator.stopSimulator() else coordinator.startSimulator()
            },
            monitorLabel = monitorLabel,
            monitorError = floating.error,
            toggleMonitor = {
                dashboardFocus = DashboardControl.PIP
                if (monitorLabel == "PiP") enterPip() else toggleFloating()
            },
            keepAwake = keepAwake,
            toggleKeepAwake = toggleKeepAwake,
        )
        MonitoringScreen.CAMERA -> FullCameraScreen(camera, owner, dashboard, showOverlay) {
            showOverlay = !showOverlay
        }
        MonitoringScreen.DIAGNOSTICS -> CameraProofScreen(coordinator, setup, theme, selectTheme) { screen = screen.back() }
    }
    if (explainFloatingPermission) {
        Dialog(onDismissRequest = dismissFloatingPermission) {
            val settingsFocus = remember { FocusRequester() }
            Column(
                Modifier.background(AppSurface, RoundedCornerShape(14.dp)).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("Floating monitor", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Allow BambuTV to display over other apps to see the printer while you use Google TV. " +
                        "In Settings, select BambuTV and grant access. Then return and select Floating monitor again.",
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = openFloatingSettings, modifier = Modifier.focusRequester(settingsFocus)) {
                        Text("Open Settings")
                    }
                    Button(onClick = dismissFloatingPermission) { Text("Cancel") }
                }
            }
            LaunchedEffect(Unit) { settingsFocus.requestFocus() }
        }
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
    returnFocus: DashboardControl,
    open: (MonitoringScreen) -> Unit,
    toggleSimulator: () -> Unit,
    monitorLabel: String?,
    monitorError: String?,
    toggleMonitor: () -> Unit,
    keepAwake: Boolean,
    toggleKeepAwake: () -> Unit,
) {
    val cameraFocus = remember { FocusRequester() }
    val diagnosticsFocus = remember { FocusRequester() }
    val pipFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        when (returnFocus) {
            DashboardControl.DIAGNOSTICS -> diagnosticsFocus
            DashboardControl.PIP -> if (monitorLabel != null) pipFocus else cameraFocus
            DashboardControl.CAMERA -> cameraFocus
        }.requestFocus()
    }
    Column(
        Modifier.fillMaxSize().background(AppBackground).padding(horizontal = 32.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrandTitle()
            if (owner.isSimulation) SimulationLabel(owner)
            val mqttColor = when (mqttPhase) {
                MqttPhase.LIVE -> AppConnected
                MqttPhase.FAILED -> AppError
                MqttPhase.STALE, MqttPhase.RECONNECTING -> AppWarning
                else -> AppMuted
            }
            val cameraColor = when (camera.phase) {
                CameraPhase.PLAYING -> AppConnected
                CameraPhase.FAILED -> AppError
                CameraPhase.RECONNECTING, CameraPhase.REBUFFERING -> AppWarning
                else -> AppMuted
            }
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = mqttColor)) { append("MQTT · ${mqttPhase.summary()}") }
                    append("    |    ")
                    withStyle(SpanStyle(color = cameraColor)) { append(cameraStatus(camera, owner)) }
                },
                color = AppMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        state.alert?.let { AlertBanner(it) }
        DashboardHero(
            modifier = Modifier.fillMaxWidth().weight(1f),
            camera = { CameraPreview(camera, owner, it) },
        ) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.width(1.dp).fillMaxHeight().background(AppMuted.copy(alpha = .24f)))
                Column(
                    Modifier.fillMaxSize().padding(start = 20.dp),
                    verticalArrangement = Arrangement.SpaceEvenly,
                ) {
                    Column {
                        Text(state.printer.takeUnless { it == "—" } ?: "Printer state unavailable",
                            color = AppText, style = MaterialTheme.typography.titleLarge)
                        state.speed?.let { Text(it, color = AppMuted, style = MaterialTheme.typography.bodyMedium) }
                    }
                    Text(
                        state.jobName.takeUnless { it == "—" } ?: "Job name unavailable",
                        color = AppText, style = MaterialTheme.typography.titleMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Text(state.progress, color = if (state.progressFresh) AppAccent else AppMuted,
                            style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.SemiBold))
                        Column(horizontalAlignment = Alignment.End) {
                            Text(state.remaining, color = AppText, style = MaterialTheme.typography.headlineSmall)
                            Text("Remaining", color = AppMuted, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    ProgressTrack(state)
                    Reading("Estimated finish", state.completion?.let(::finishTime) ?: "—")
                    Reading("Layer", state.layers)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(AppMuted.copy(alpha = .24f)))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text("Temperatures · actual / target", color = AppMuted, style = MaterialTheme.typography.bodyMedium)
                val measuredNozzles = state.nozzles.filter { it.values != "— / —" }
                val nozzles = when {
                    measuredNozzles.isNotEmpty() -> measuredNozzles.take(2)
                    state.unassignedNozzle != null -> listOf(state.unassignedNozzle.copy(label = "Nozzle"))
                    else -> state.nozzles.take(2).ifEmpty { listOf(TemperatureDisplay("Nozzle", "— / —")) }
                }
                (nozzles + state.bed).forEach { Reading(it.label, it.values) }
                state.chamber?.let { Reading("Chamber", it) }
                if (state.nozzles.size > nozzles.count { it in state.nozzles }) {
                    Text("More extruder details in diagnostics", color = AppMuted)
                }
            }
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val module = state.ams.firstOrNull()
                val heading = when {
                    module == null -> "AMS unavailable"
                    state.ams.size > 1 -> "${state.ams.size} reported AMS modules · showing AMS ${module.id}"
                    else -> "AMS ${module.id}"
                }
                Text(if (module?.stale == true) "$heading · stale" else heading, color = AppMuted)
                if (module != null) {
                    val featured = module.trays.sortedByDescending { it.active }.take(4).sortedBy { it.id }
                    for (pair in featured.chunked(2)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (tray in pair) FilamentReading("Tray ${tray.id}", tray, Modifier.weight(1f))
                            if (pair.size == 1) Box(Modifier.weight(1f))
                        }
                    }
                    if (featured.size < module.trays.size) Text("More trays in diagnostics", color = AppMuted)
                }
            }
        }
        monitorError?.let { Text(it, color = AppWarning, style = MaterialTheme.typography.bodySmall) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { open(MonitoringScreen.CAMERA) }, modifier = Modifier.focusRequester(cameraFocus)) {
                Text("Full-screen camera")
            }
            Button(onClick = { open(MonitoringScreen.DIAGNOSTICS) }, modifier = Modifier.focusRequester(diagnosticsFocus)) {
                Text("Setup & diagnostics")
            }
            Button(onClick = toggleSimulator) {
                Text(if (owner.simulationActive) "Stop simulation" else "Start simulation")
            }
            Button(onClick = toggleKeepAwake) {
                Text(if (keepAwake) "Keep awake: On" else "Keep awake: Off")
            }
            monitorLabel?.let { label ->
                Button(onClick = toggleMonitor, modifier = Modifier.focusRequester(pipFocus)) {
                    Text(label)
                }
            }
        }
    }
}

@Composable
private fun BrandTitle() {
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(R.drawable.brand_mark),
            colorFilter = ColorFilter.tint(AppAccent),
            contentDescription = null,
            modifier = Modifier.size(width = 40.dp, height = 30.4.dp),
        )
        val accent = AppAccent
        Text(
            text = buildAnnotatedString {
                append("Bambu")
                withStyle(SpanStyle(color = accent)) { append("TV") }
            },
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = AppText,
            maxLines = 1,
        )
    }
}

@Composable
private fun AlertBanner(alert: String, modifier: Modifier = Modifier) {
    Text(
        alert,
        modifier.background(AppWarning.copy(alpha = .12f), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
        color = AppWarning,
        style = MaterialTheme.typography.titleMedium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun ProgressTrack(state: DashboardState) {
    val percentage = state.progressPercent
    Box(
        Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)).background(AppMuted.copy(alpha = .24f))
            .semantics {
                if (percentage != null) progressBarRangeInfo = ProgressBarRangeInfo(percentage.toFloat(), 0f..100f)
            },
    ) {
        if (percentage != null) {
            Box(Modifier.fillMaxWidth(percentage / 100f).fillMaxHeight()
                .background(if (state.progressFresh) AppAccent else AppMuted))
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
internal fun FilamentReading(label: String, slot: FilamentDisplay, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        slot.rgb?.let { rgb ->
            val shape = RoundedCornerShape(4.dp)
            Box(Modifier.size(14.dp).background(Color(0xff000000.toInt() or rgb), shape).border(1.dp, AppMuted, shape))
        }
        val suffix = if (slot.colorStale) " · color stale" else ""
        Text(
            "$label${if (slot.active) " (active)" else ""} · ${slot.material}$suffix",
            color = if (slot.active) AppAccent else AppText,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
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
    val zoomFocus = remember { FocusRequester() }
    var overlayFocused by remember { mutableStateOf(false) }
    var zoom by remember { mutableStateOf(CameraZoom()) }
    var zoomPanelOpen by remember { mutableStateOf(false) }
    var panning by remember { mutableStateOf(false) }
    val alert = state.alert
    var showAlert by remember(alert) { mutableStateOf(alert != null) }
    LaunchedEffect(alert) {
        if (alert != null) {
            delay(7_000)
            showAlert = false
        }
    }
    LaunchedEffect(Unit) { overlayFocus.requestFocus() }
    BackHandler(enabled = zoomPanelOpen) {
        if (panning) {
            panning = false
        } else {
            zoomPanelOpen = false
            zoomFocus.requestFocus()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val aspectRatio = if (owner.isSimulation) SYNTHETIC_CAMERA_ASPECT_RATIO else camera.aspectRatio
        val viewport = aspectRatio?.let { CameraViewport(constraints.maxWidth, constraints.maxHeight, it) }
        val displayedZoom = viewport?.let(zoom::clamp) ?: zoom.centered()
        LaunchedEffect(viewport) {
            if (viewport != null) zoom = zoom.clamp(viewport)
        }
        CameraPreview(camera, owner, Modifier.fillMaxSize(), zoom = displayedZoom)
        if (showAlert && alert != null) {
            AlertBanner(alert, Modifier.align(Alignment.TopCenter).padding(start = 32.dp, top = 62.dp, end = 32.dp))
        }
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
                Text(
                    state.progress,
                    color = if (state.progressFresh) AppAccent else AppMuted,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text("Remaining  ${state.remaining}", color = AppText, style = MaterialTheme.typography.titleMedium)
            }
        }
        Column(
            Modifier.align(Alignment.BottomEnd).padding(28.dp).onPreviewKeyEvent { event ->
                if (!panning) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown -> {
                        if (event.type == KeyEventType.KeyDown && viewport != null) {
                            val horizontal = when (event.key) {
                                Key.DirectionLeft -> -1
                                Key.DirectionRight -> 1
                                else -> 0
                            }
                            val vertical = when (event.key) {
                                Key.DirectionUp -> -1
                                Key.DirectionDown -> 1
                                else -> 0
                            }
                            zoom = zoom.panBy(horizontal, vertical, viewport)
                        }
                        true
                    }
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        if (event.type == KeyEventType.KeyUp) panning = false
                        true
                    }
                    else -> false
                }
            },
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.End,
        ) {
            if (zoomPanelOpen) {
                CameraZoomControls(
                    zoom = zoom,
                    panning = panning,
                    changeZoom = { zoom = zoom.zoomBy(it, viewport) },
                    startPan = { panning = true },
                    reset = { zoom = CameraZoom() },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = { zoomPanelOpen = !zoomPanelOpen },
                    modifier = Modifier.focusRequester(zoomFocus),
                ) {
                    Text(if (zoomPanelOpen) "Close zoom" else "Zoom")
                }
                Button(
                    onClick = toggleOverlay,
                    modifier = Modifier.focusRequester(overlayFocus)
                        .onFocusChanged { overlayFocused = it.isFocused },
                    colors = ButtonDefaults.colors(
                        containerColor = if (overlayFocused) AppAccent else AppSurface,
                        contentColor = if (overlayFocused) AppBackground else AppText,
                        focusedContainerColor = AppAccent,
                        focusedContentColor = AppBackground,
                    ),
                ) {
                    Text(if (showOverlay) "Hide telemetry" else "Show telemetry")
                }
            }
        }
    }
}

@Composable
private fun CameraZoomControls(
    zoom: CameraZoom,
    panning: Boolean,
    changeZoom: (Int) -> Unit,
    startPan: () -> Unit,
    reset: () -> Unit,
) {
    val initialFocus = remember { FocusRequester() }
    val focusZoomIn = remember { zoom.canZoomIn }
    LaunchedEffect(Unit) { initialFocus.requestFocus() }
    Column(
        Modifier.background(AppBackground.copy(alpha = .94f), RoundedCornerShape(14.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.End,
    ) {
        if (panning) {
            Text("Pan mode · Use the D-pad · Select or Back to finish", color = AppWarning)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = { changeZoom(-1) },
                modifier = if (focusZoomIn) Modifier else Modifier.focusRequester(initialFocus),
                enabled = zoom.canZoomOut,
            ) {
                Text("−", Modifier.semantics { contentDescription = "Zoom out" })
            }
            Text(zoom.label, color = AppText, style = MaterialTheme.typography.titleMedium)
            Button(
                onClick = { changeZoom(1) },
                modifier = if (focusZoomIn) Modifier.focusRequester(initialFocus) else Modifier,
                enabled = zoom.canZoomIn,
            ) {
                Text("+", Modifier.semantics { contentDescription = "Zoom in" })
            }
            Button(onClick = startPan, enabled = zoom.canZoomOut) { Text("Pan") }
            Button(onClick = reset) { Text("Reset") }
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

internal fun finishTime(instant: Instant): String =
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
