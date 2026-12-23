package cz.marsian.bambutv.presentation.camera

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import cz.marsian.bambutv.AppBackground
import cz.marsian.bambutv.AppError
import cz.marsian.bambutv.AppMuted
import cz.marsian.bambutv.AppSurface
import cz.marsian.bambutv.AppText
import cz.marsian.bambutv.AppWarning
import cz.marsian.bambutv.BambuGreen
import cz.marsian.bambutv.data.camera.CameraEndpoint
import cz.marsian.bambutv.data.camera.CameraPhase
import cz.marsian.bambutv.data.printer.MqttPhase
import cz.marsian.bambutv.data.printer.MqttSessionState
import cz.marsian.bambutv.data.printer.SimulatorScenario
import cz.marsian.bambutv.data.printer.TelemetrySource
import cz.marsian.bambutv.data.session.PrinterConfiguration
import cz.marsian.bambutv.data.session.PrinterSessionCoordinator
import cz.marsian.bambutv.data.session.TelemetrySourceMode
import cz.marsian.bambutv.presentation.forMode

@Composable
internal fun CameraProofScreen(coordinator: PrinterSessionCoordinator, back: () -> Unit) {
    val backFocus = remember { FocusRequester() }
    val simulatorFocus = remember { FocusRequester() }
    val host = remember { TextFieldState() }
    val serial = remember { TextFieldState() }
    val accessCode = remember { TextFieldState() }
    var setupError by remember { mutableStateOf<String?>(null) }
    val owner by coordinator.state.collectAsState()
    val mqtt by coordinator.mqttState.collectAsState()
    val camera by coordinator.cameraState.collectAsState()
    val visibleMqtt = mqtt.forMode(owner.sourceMode)
    val simulating = owner.sourceMode == TelemetrySourceMode.SIMULATED && owner.mqttDesired
    var scenario by remember { mutableStateOf(owner.simulatorScenario) }
    LaunchedEffect(Unit) { backFocus.requestFocus() }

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
            if (!owner.hasConfiguration) {
                SetupField(
                    "Printer address", "IP address or hostname", host,
                )
                SetupField(
                    "Printer serial", "TLS certificate identity", serial,
                )
                SetupField(
                    "LAN access code", "Required to connect", accessCode,
                    secret = true,
                )
            }
            Button(
                onClick = {
                    if (owner.hasConfiguration) {
                        coordinator.stopAll()
                    } else {
                        val config = PrinterConfiguration(
                            host.text.toString().trim(),
                            serial.text.toString().trim(),
                            accessCode.text.toString(),
                        )
                        setupError = runCatching {
                            CameraEndpoint.create(config.host, config.serial, config.accessCode)
                        }.exceptionOrNull()?.message
                        if (setupError == null) {
                            coordinator.connectBoth(config)
                            accessCode.edit { replace(0, length, "") }
                        }
                    }
                },
                modifier = Modifier.focusProperties { down = simulatorFocus }.fillMaxWidth(),
            ) {
                Text(if (owner.hasConfiguration) "Disconnect all" else "Connect printer")
            }
            setupError?.let { Text(it, color = AppError, style = MaterialTheme.typography.bodySmall) }
            Text("Simulator · ${scenario.label}", color = AppWarning, style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(modifier = Modifier.focusRequester(simulatorFocus), onClick = {
                    accessCode.edit { replace(0, length, "") }
                    setupError = null
                    if (simulating) coordinator.stopSimulator() else coordinator.startSimulator(scenario)
                }) { Text(if (simulating) "Stop simulation" else "Start simulation") }
                Button(onClick = {
                    scenario = SimulatorScenario.entries[(scenario.ordinal + 1) % SimulatorScenario.entries.size]
                    if (simulating) coordinator.startSimulator(scenario)
                }) { Text("Next") }
            }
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
                        (!owner.cameraDesired || camera.phase in setOf(CameraPhase.FAILED, CameraPhase.INTERRUPTED))
                    ) {
                        Button(onClick = coordinator::retryCamera) { Text("Retry camera") }
                    }
                    if (owner.cameraDesired) {
                        Button(onClick = coordinator::stopCamera) { Text("Disconnect camera") }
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
            TelemetryPanel(visibleMqtt)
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
                if (owner.hasConfiguration && (!owner.mqttDesired || mqtt.phase == MqttPhase.FAILED)) {
                    Button(onClick = coordinator::retryMqtt) { Text("Retry MQTT") }
                }
                if (owner.hasConfiguration && owner.mqttDesired) {
                    Button(onClick = coordinator::stopMqtt) { Text("Disconnect MQTT") }
                }
            }
        }
    }
}

@Composable
private fun TelemetryPanel(state: MqttSessionState) {
    fun value(field: String, raw: String?): String {
        if (raw == null) return "— · unavailable"
        if (state.source == TelemetrySource.SIMULATOR) {
            return "$raw  • SIMULATED${if (state.isFieldLive(field)) "" else " · stale"}"
        }
        return if (state.isFieldLive(field)) "$raw  • live" else "$raw  • stale"
    }
    fun layerValue(): String {
        val current = state.telemetry.job.currentLayer
        val total = state.telemetry.job.totalLayers
        if (current == null && total == null) return "—"
        return "${value("layer", current?.toString())} / ${value("totalLayers", total?.toString())}"
    }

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
            Text(value("state", state.telemetry.job.state), style = MaterialTheme.typography.titleMedium, color = AppText)
            Text("Progress  ${value("progress", state.telemetry.job.progressPercent?.let { "$it%" })}", style = MaterialTheme.typography.bodyMedium, color = AppText)
            Text("Remaining  ${value("remaining", state.telemetry.job.remainingMinutes?.let(::formatMinutes))}", style = MaterialTheme.typography.bodyMedium, color = AppText)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("TEMPERATURES  ·  LAYERS", style = MaterialTheme.typography.labelLarge, color = AppMuted)
            Text("Layer  ${layerValue()}", style = MaterialTheme.typography.bodyMedium, color = AppText)
            Text("Nozzle  ${value("nozzle", state.telemetry.temperatures.nozzleTemperatureC?.let { "${formatTemperature(it)} °C" })}", style = MaterialTheme.typography.bodyMedium, color = AppText)
            Text("Bed  ${value("bed", state.telemetry.temperatures.bedTemperatureC?.let { "${formatTemperature(it)} °C" })}   ·   AMS  ${value("amsCount", state.telemetry.ams.reportedModuleCount?.let { "$it module(s) reported" })}", style = MaterialTheme.typography.bodyMedium, color = AppText)
        }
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

private fun formatMinutes(minutes: Int): String {
    val hours = minutes / 60
    val remainder = minutes % 60
    return if (hours > 0) "${hours}h ${remainder}m" else "${remainder}m"
}

private fun formatTemperature(value: Double): String =
    if (value % 1.0 == 0.0) value.toInt().toString() else "%.1f".format(java.util.Locale.US, value)

@Composable
private fun SetupField(
    label: String,
    placeholder: String,
    state: TextFieldState,
    secret: Boolean = false,
) {
    var editing by remember { mutableStateOf(false) }
    val fieldFocus = remember { FocusRequester() }
    val buttonFocus = remember { FocusRequester() }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = AppMuted)
        Button(
            onClick = { editing = true },
            modifier = Modifier.fillMaxWidth().focusRequester(buttonFocus),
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
        val finishEditing = { editing = false }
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
                        state = state, modifier = modifier, textStyle = textStyle,
                        cursorBrush = SolidColor(BambuGreen), keyboardOptions = options,
                        onKeyboardAction = done, textObfuscationMode = TextObfuscationMode.Hidden,
                    )
                } else {
                    BasicTextField(
                        state = state, modifier = modifier, textStyle = textStyle,
                        cursorBrush = SolidColor(BambuGreen), keyboardOptions = options,
                        onKeyboardAction = done, lineLimits = TextFieldLineLimits.SingleLine,
                    )
                }
                Button(onClick = finishEditing) { Text("Done") }
            }
            LaunchedEffect(Unit) { fieldFocus.requestFocus() }
        }
    }
    LaunchedEffect(editing) {
        if (!editing && state.text.isNotEmpty()) buttonFocus.requestFocus()
    }
}
