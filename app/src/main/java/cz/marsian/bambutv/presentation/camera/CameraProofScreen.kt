package cz.marsian.bambutv.presentation.camera

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.inputText
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import cz.marsian.bambutv.CinemaTheme
import cz.marsian.bambutv.AppBackground
import cz.marsian.bambutv.AppError
import cz.marsian.bambutv.AppMuted
import cz.marsian.bambutv.AppSurface
import cz.marsian.bambutv.AppText
import cz.marsian.bambutv.AppWarning
import cz.marsian.bambutv.AppAccent
import cz.marsian.bambutv.data.session.PrinterSetup
import cz.marsian.bambutv.data.camera.CameraPhase
import cz.marsian.bambutv.data.printer.MqttPhase
import cz.marsian.bambutv.data.printer.MqttSessionState
import cz.marsian.bambutv.data.printer.SimulatorScenario
import cz.marsian.bambutv.data.printer.TelemetrySource
import cz.marsian.bambutv.data.session.PrinterSessionCoordinator
import cz.marsian.bambutv.data.session.TelemetrySourceMode
import cz.marsian.bambutv.presentation.AppearanceSection
import cz.marsian.bambutv.presentation.forOwner
import cz.marsian.bambutv.presentation.DashboardState
import cz.marsian.bambutv.presentation.FilamentDisplay
import cz.marsian.bambutv.presentation.FilamentReading
import cz.marsian.bambutv.presentation.dashboard
import java.time.Instant

@Composable
internal fun CameraProofScreen(
    coordinator: PrinterSessionCoordinator,
    setup: PrinterSetup,
    theme: CinemaTheme,
    selectTheme: suspend (CinemaTheme) -> Unit,
    back: () -> Unit,
) {
    val backFocus = remember { FocusRequester() }
    val simulatorFocus = remember { FocusRequester() }
    val nextScenarioFocus = remember { FocusRequester() }
    val setupState by setup.state.collectAsState()
    val saved = setupState.saved
    var editing by remember(saved) { mutableStateOf(false) }
    var confirmingForget by remember { mutableStateOf(false) }
    var returnToForget by remember { mutableStateOf(false) }
    val host = remember(saved, editing) { TextFieldState(saved?.host.orEmpty()) }
    val serial = remember(saved, editing) { TextFieldState(saved?.serial.orEmpty()) }
    val accessCode = remember(saved, editing) { TextFieldState() }
    val forgetFocus = remember { FocusRequester() }
    val addressFocus = remember { FocusRequester() }
    var saveRequested by remember { mutableStateOf(false) }
    val owner by coordinator.state.collectAsState()
    val mqtt by coordinator.mqttState.collectAsState()
    val camera by coordinator.cameraState.collectAsState()
    val visibleMqtt = mqtt.forOwner(owner)
    val dashboard = visibleMqtt.dashboard(Instant.now())
    val telemetryFocus = remember { FocusRequester() }
    var showTelemetry by remember { mutableStateOf(false) }
    var restoreTelemetryFocus by remember { mutableStateOf(false) }
    LaunchedEffect(showTelemetry) {
        if (!showTelemetry && restoreTelemetryFocus) {
            telemetryFocus.requestFocus()
            restoreTelemetryFocus = false
        }
    }
    val simulating = owner.sourceMode == TelemetrySourceMode.SIMULATED && owner.mqttDesired
    var scenario by remember { mutableStateOf(owner.simulatorScenario) }
    LaunchedEffect(Unit) { backFocus.requestFocus() }
    LaunchedEffect(confirmingForget) {
        if (!confirmingForget && returnToForget) {
            forgetFocus.requestFocus()
            returnToForget = false
        }
    }
    LaunchedEffect(editing) { if (editing) addressFocus.requestFocus() }
    LaunchedEffect(setupState.busy, saveRequested) {
        if (saveRequested && !setupState.busy) {
            saveRequested = false
            if (setupState.error == null && saved != null) {
                editing = false
                backFocus.requestFocus()
                accessCode.edit { replace(0, length, "") }
            }
        }
    }

    Row(
        Modifier.fillMaxSize().background(AppBackground).padding(horizontal = 28.dp, vertical = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Column(
            Modifier.width(300.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Button(back, Modifier.focusRequester(backFocus)) { Text("Back to dashboard") }
            Text("Setup & diagnostics", style = MaterialTheme.typography.headlineSmall, color = AppText)
            if (setupState.busy) {
                Text("Working with saved printer…", color = AppMuted)
            }
            setupState.error?.let { Text(it, color = AppError, style = MaterialTheme.typography.bodySmall) }
            if (saved != null && !editing) {
                Text("Printer address  ${saved.host}", color = AppText)
                Text("Printer serial  ${saved.serial}", color = AppText)
                val liveDesired = owner.sourceMode == TelemetrySourceMode.LIVE &&
                    (owner.cameraDesired || owner.mqttDesired)
                Button(
                    enabled = !setupState.busy,
                    onClick = { if (liveDesired) coordinator.stopAll() else setup.connectSaved() },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (liveDesired) "Disconnect all" else "Connect saved printer") }
                Button(
                    enabled = !setupState.busy,
                    onClick = { editing = true },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Edit printer") }
            }
            if (editing || (saved == null && !setupState.busy)) {
                SetupField("Printer address", "IP address or hostname", host, focus = addressFocus)
                SetupField("Printer serial", "TLS certificate identity", serial)
                SetupField(
                    "LAN access code",
                    if (saved == null) "Required to connect" else "Enter a new code or keep the saved code",
                    accessCode,
                    secret = true,
                )
                Button(
                    enabled = !setupState.busy,
                    onClick = {
                        setup.saveAndConnect(host.text.toString(), serial.text.toString(), accessCode.text.toString())
                        saveRequested = setup.state.value.busy
                    },
                    modifier = Modifier.fillMaxWidth().focusProperties {
                        if (!editing && !setupState.canForget) down = simulatorFocus
                    },
                ) { Text(if (setupState.busy) "Saving printer…" else "Save and connect") }
                if (editing) {
                    Button(
                        enabled = !setupState.busy,
                        onClick = { editing = false },
                    ) { Text("Cancel edit") }
                }
            }
            if (setupState.canForget && !editing) {
                Button(
                    enabled = !setupState.busy,
                    onClick = { confirmingForget = true },
                    modifier = Modifier.fillMaxWidth().focusRequester(forgetFocus)
                        .focusProperties { down = simulatorFocus },
                ) { Text("Forget printer") }
            }
            Text("Simulator · ${scenario.label}", color = AppWarning, style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !setupState.busy, modifier = Modifier.focusRequester(simulatorFocus), onClick = {
                    accessCode.edit { replace(0, length, "") }
                    if (simulating) coordinator.stopSimulator() else coordinator.startSimulator(scenario)
                }) { Text(if (simulating) "Stop simulation" else "Start simulation") }
                Button(
                    modifier = Modifier.focusRequester(nextScenarioFocus).focusProperties { right = telemetryFocus },
                    onClick = {
                        scenario = SimulatorScenario.entries[(scenario.ordinal + 1) % SimulatorScenario.entries.size]
                        if (simulating) coordinator.startSimulator(scenario)
                    },
                ) { Text("Next") }
            }
            AppearanceSection(theme, selectTheme)
        }

        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(if (camera.phase == CameraPhase.PLAYING) "Live camera" else "Camera",
                    style = MaterialTheme.typography.titleLarge, color = AppText)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (owner.hasConfiguration &&
                        (!owner.cameraDesired || camera.phase in setOf(CameraPhase.FAILED, CameraPhase.RECONNECTING))
                    ) {
                        Button(enabled = !setupState.busy, onClick = coordinator::retryCamera) { Text("Retry camera") }
                    }
                    if (owner.cameraDesired) {
                        Button(enabled = !setupState.busy, onClick = coordinator::stopCamera) { Text("Disconnect camera") }
                    }
                }
            }

            CameraPreview(camera, owner, Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(14.dp)))
            Text(
                "Decoded size  ${camera.resolution ?: "—"}     ·     First frame  ${camera.firstFrameMillis?.let { "$it ms" } ?: "—"}",
                color = AppMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
            camera.diagnostic?.let {
                Text(it, color = AppWarning, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            TelemetryPanel(visibleMqtt, dashboard)
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    visibleMqtt.diagnostic ?: "MQTT · ${visibleMqtt.phase.label()} · ${visibleMqtt.source.label(visibleMqtt.phase)}",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (visibleMqtt.phase == MqttPhase.FAILED) AppError else AppMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Button(
                    onClick = { showTelemetry = true },
                    modifier = Modifier.focusRequester(telemetryFocus).focusProperties { left = nextScenarioFocus },
                ) {
                    Text("Telemetry details")
                }
                if (owner.hasConfiguration && (!owner.mqttDesired || visibleMqtt.phase in setOf(MqttPhase.FAILED, MqttPhase.RECONNECTING))) {
                    Button(enabled = !setupState.busy, onClick = coordinator::retryMqtt) { Text("Retry MQTT") }
                }
                if (owner.hasConfiguration && owner.mqttDesired) {
                    Button(enabled = !setupState.busy, onClick = coordinator::stopMqtt) { Text("Disconnect MQTT") }
                }
            }
        }
    }
    if (showTelemetry) {
        TelemetryDetails(dashboard, visibleMqtt.simulated) {
            restoreTelemetryFocus = true
            showTelemetry = false
        }
    }
    if (confirmingForget) {
        val cancelFocus = remember { FocusRequester() }
        val cancel: () -> Unit = {
            returnToForget = true
            confirmingForget = false
        }
        Dialog(onDismissRequest = cancel) {
            Column(
                Modifier.fillMaxWidth().background(AppSurface, RoundedCornerShape(16.dp)).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Forget this printer?", style = MaterialTheme.typography.titleLarge)
                Text("This removes the saved address, serial and LAN access code.")
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = cancel, modifier = Modifier.focusRequester(cancelFocus)) { Text("Cancel") }
                    Button(onClick = {
                        confirmingForget = false
                        backFocus.requestFocus()
                        setup.forget()
                    }) { Text("Forget") }
                }
            }
            LaunchedEffect(Unit) { cancelFocus.requestFocus() }
        }
    }
}

@Composable
private fun TelemetryPanel(state: MqttSessionState, dashboard: DashboardState) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(AppSurface)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("PRINTER  ·  ${state.phase.label()}", style = MaterialTheme.typography.labelLarge, color = AppMuted)
            Text(dashboard.printer, style = MaterialTheme.typography.titleMedium, color = AppText)
            Text("Progress  ${dashboard.progress}", style = MaterialTheme.typography.bodyMedium, color = AppText)
            Text("Remaining  ${dashboard.remaining}", style = MaterialTheme.typography.bodyMedium, color = AppText)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("TEMPERATURES  ·  LAYERS", style = MaterialTheme.typography.labelLarge, color = AppMuted)
            Text("Layer  ${dashboard.layers}", style = MaterialTheme.typography.bodyMedium, color = AppText)
            Text("Bed  ${dashboard.bed.values}", style = MaterialTheme.typography.bodyMedium, color = AppText)
            Text("Job  ${dashboard.jobName}", style = MaterialTheme.typography.bodyMedium, color = AppText,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun TelemetryDetails(state: DashboardState, simulated: Boolean, close: () -> Unit) {
    val rows = buildList<Pair<String, FilamentDisplay?>> {
        add("Job  ${state.jobName}" to null)
        add("Temperatures · actual / target" to null)
        for (nozzle in state.nozzles) {
            add("${nozzle.label}  ${nozzle.values}   ·   Diameter  ${nozzle.diameter}" to null)
        }
        add("Bed  ${state.bed.values}" to null)
        for (module in state.ams) {
            add("AMS ${module.id}${if (module.stale) " · stale" else ""}   ·   Temperature  ${module.temperature}" to null)
            for (slot in module.trays) add("AMS ${module.id} · Tray ${slot.id}" to slot)
        }
        for (slot in state.external) add("External slot ${slot.id}" to slot)
        state.unassignedNozzle?.let { add("${it.label}  ${it.values}" to null) }
        for (detail in state.healthDetails + state.operationalDetails) add(detail to null)
        for (module in state.ams) {
            for (detail in module.environment) add("AMS ${module.id} · $detail" to null)
        }
    }.chunked(5)
    var page by remember { mutableStateOf(0) }
    val displayed = page.coerceAtMost(rows.lastIndex)
    val closeFocus = remember { FocusRequester() }
    Dialog(onDismissRequest = close) {
        Column(
            Modifier.fillMaxWidth().background(AppSurface, RoundedCornerShape(16.dp)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                if (simulated) "Telemetry details · SIMULATED" else "Telemetry details",
                style = MaterialTheme.typography.titleLarge, color = AppText,
            )
            for ((label, slot) in rows[displayed]) {
                if (slot != null) FilamentReading(label, slot)
                else Text(label, color = AppText, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(close, Modifier.focusRequester(closeFocus)) { Text("Close") }
                if (rows.size > 1) {
                    Button(onClick = { page = (displayed + 1) % rows.size }) { Text("Next page") }
                    Text("${displayed + 1} / ${rows.size}", color = AppMuted)
                }
            }
        }
        LaunchedEffect(Unit) { closeFocus.requestFocus() }
    }
}

private fun MqttPhase.label(): String = when (this) {
    MqttPhase.DISCONNECTED -> "Disconnected"
    MqttPhase.CONNECTING -> "Connecting"
    MqttPhase.SUBSCRIBING -> "Connected; subscribing"
    MqttPhase.WAITING_FOR_DATA -> "Subscribed; waiting for data"
    MqttPhase.LIVE -> "Live telemetry"
    MqttPhase.STALE -> "Stale telemetry"
    MqttPhase.RECONNECTING -> "Reconnecting"
    MqttPhase.FAILED -> "Connection failed"
    MqttPhase.SIMULATED -> "SIMULATED"
}

private fun TelemetrySource.label(phase: MqttPhase): String = when (this) {
    TelemetrySource.NONE -> "no source"
    TelemetrySource.LIVE_PRINTER -> if (phase == MqttPhase.DISCONNECTED) "last-known live data" else "live source"
    TelemetrySource.SIMULATOR -> if (phase == MqttPhase.SIMULATED) "SIMULATED" else "SIMULATED snapshot"
}

@Composable
private fun SetupField(
    label: String,
    placeholder: String,
    state: TextFieldState,
    secret: Boolean = false,
    focus: FocusRequester = remember { FocusRequester() },
) {
    var editing by remember { mutableStateOf(false) }
    val fieldFocus = remember { FocusRequester() }
    var returnFocus by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = AppMuted)
        Button(
            onClick = { editing = true },
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
        ) {
            val value = when {
                state.text.isEmpty() -> placeholder
                secret -> "••••••••"
                else -> state.text.toString()
            }
            Text(value, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }

    if (editing) {
        val finishEditing = {
            returnFocus = true
            editing = false
        }
        Dialog(onDismissRequest = finishEditing) {
            Column(
                Modifier.fillMaxWidth().background(AppSurface, RoundedCornerShape(16.dp)).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(label, style = MaterialTheme.typography.titleLarge, color = AppText)
                val modifier = Modifier.fillMaxWidth().focusRequester(fieldFocus)
                    .background(AppBackground, RoundedCornerShape(8.dp)).padding(14.dp)
                val textStyle = MaterialTheme.typography.bodyLarge.copy(color = AppText)
                val options = KeyboardOptions(
                    keyboardType = if (secret) KeyboardType.Password else KeyboardType.Ascii,
                    imeAction = ImeAction.Done,
                )
                val done = KeyboardActionHandler { finishEditing() }
                if (secret) {
                    BasicSecureTextField(
                        state = state,
                        modifier = modifier.semantics {
                            // Keep the editable node available without exposing raw input to accessibility.
                            val masked = AnnotatedString("•".repeat(state.text.length))
                            editableText = masked
                            inputText = masked
                        },
                        textStyle = textStyle,
                        cursorBrush = SolidColor(AppAccent), keyboardOptions = options,
                        onKeyboardAction = done, textObfuscationMode = TextObfuscationMode.Hidden,
                    )
                } else {
                    BasicTextField(
                        state = state, modifier = modifier, textStyle = textStyle,
                        cursorBrush = SolidColor(AppAccent), keyboardOptions = options,
                        onKeyboardAction = done, lineLimits = TextFieldLineLimits.SingleLine,
                    )
                }
                Button(onClick = finishEditing) { Text("Done") }
            }
            LaunchedEffect(Unit) { fieldFocus.requestFocus() }
        }
    }
    LaunchedEffect(editing) {
        if (!editing && returnFocus) {
            focus.requestFocus()
            returnFocus = false
        }
    }
}
