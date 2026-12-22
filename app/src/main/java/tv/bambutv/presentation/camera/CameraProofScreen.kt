package tv.bambutv.presentation.camera

import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import tv.bambutv.AppBackground
import tv.bambutv.AppError
import tv.bambutv.AppMuted
import tv.bambutv.AppSurface
import tv.bambutv.AppText
import tv.bambutv.AppWarning
import tv.bambutv.BambuGreen
import tv.bambutv.data.camera.CameraPhase
import tv.bambutv.data.camera.CameraSessionState
import tv.bambutv.data.printer.MqttPhase
import tv.bambutv.data.printer.MqttSessionState
import tv.bambutv.data.printer.TelemetrySource
import tv.bambutv.data.session.PrinterConfiguration
import tv.bambutv.data.session.PrinterSessionCoordinator
import tv.bambutv.data.session.TelemetrySourceMode

@Composable
internal fun CameraProofScreen(coordinator: PrinterSessionCoordinator) {
    val hostFocusRequester = remember { FocusRequester() }
    val serialFocusRequester = remember { FocusRequester() }
    val accessCodeFocusRequester = remember { FocusRequester() }
    val connectFocusRequester = remember { FocusRequester() }
    val simulatorFocusRequester = remember { FocusRequester() }
    var host by remember { mutableStateOf("") }
    var serial by remember { mutableStateOf("") }
    var accessCode by remember { mutableStateOf("") }
    val ownerState by coordinator.state.collectAsState()
    val mqttState by coordinator.mqttState.collectAsState()
    val cameraState by coordinator.cameraState.collectAsState()
    val fieldsLocked = ownerState.cameraDesired || ownerState.mqttDesired
    val active = fieldsLocked

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AppBackground)
            .padding(horizontal = 38.dp, vertical = 30.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(30.dp),
        ) {
            Column(
                modifier = Modifier.width(365.dp).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("BambuTV", style = MaterialTheme.typography.displaySmall, color = AppText)
                Text(
                    "Camera + MQTT proof of concept",
                    style = MaterialTheme.typography.titleMedium,
                    color = AppMuted,
                )
                Spacer(Modifier.height(6.dp))

                SetupField(
                    label = "Printer IP address or hostname",
                    placeholder = "For example, 192.168.1.25",
                    value = host,
                    onValueChange = { host = it },
                    enabled = !fieldsLocked,
                    focusRequester = hostFocusRequester,
                    onDpadDown = { serialFocusRequester.requestFocus() },
                    imeAction = ImeAction.Next,
                    onImeNext = { serialFocusRequester.requestFocus() },
                )
                SetupField(
                    label = "Printer serial number",
                    placeholder = "TLS certificate identity",
                    value = serial,
                    onValueChange = { serial = it },
                    enabled = !fieldsLocked,
                    focusRequester = serialFocusRequester,
                    onDpadUp = { hostFocusRequester.requestFocus() },
                    onDpadDown = { accessCodeFocusRequester.requestFocus() },
                    imeAction = ImeAction.Next,
                    onImeNext = { accessCodeFocusRequester.requestFocus() },
                )
                SetupField(
                    label = "LAN access code",
                    placeholder = "Held in memory for this session",
                    value = accessCode,
                    onValueChange = { accessCode = it },
                    enabled = !fieldsLocked,
                    secret = true,
                    focusRequester = accessCodeFocusRequester,
                    onDpadUp = { serialFocusRequester.requestFocus() },
                    onDpadDown = { connectFocusRequester.requestFocus() },
                )

                Button(
                    onClick = {
                        if (active) coordinator.stopAll()
                        else coordinator.connectBoth(PrinterConfiguration(host, serial, accessCode))
                    },
                    modifier = Modifier
                        .focusRequester(connectFocusRequester)
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
                                accessCodeFocusRequester.requestFocus()
                                true
                            } else if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                simulatorFocusRequester.requestFocus()
                                true
                            } else {
                                false
                            }
                        }
                        .fillMaxWidth()
                        .height(58.dp),
                ) {
                    Text(if (active) "Disconnect" else "Connect")
                }

                Button(
                    onClick = {
                        if (ownerState.sourceMode == TelemetrySourceMode.SIMULATED && ownerState.mqttDesired) {
                            coordinator.stopSimulator()
                        } else {
                            accessCode = ""
                            coordinator.startSimulator()
                        }
                    },
                    modifier = Modifier
                        .focusRequester(simulatorFocusRequester)
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
                                connectFocusRequester.requestFocus()
                                true
                            } else if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                connectFocusRequester.requestFocus()
                                true
                            } else false
                        }
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    Text(
                        if (ownerState.sourceMode == TelemetrySourceMode.SIMULATED && ownerState.mqttDesired) {
                            "Stop simulation"
                        } else "Try simulated telemetry",
                    )
                }

                Text(
                    "TLS validates the Bambu CA chain and the printer serial. " +
                        "No address or hosts-file change is needed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppMuted,
                    lineHeight = 19.sp,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "Read-only camera session. The access code is not saved.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppMuted,
                )
            }

            Column(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Live camera", style = MaterialTheme.typography.headlineSmall, color = AppText)
                    StatusLabel(cameraState.phase)
                    Button(
                        enabled = ownerState.sourceMode != TelemetrySourceMode.SIMULATED,
                        onClick = {
                            if (cameraState.phase == CameraPhase.FAILED || cameraState.phase == CameraPhase.INTERRUPTED) {
                                coordinator.retryCamera()
                            } else if (ownerState.cameraDesired) {
                                coordinator.stopCamera()
                            } else {
                                coordinator.retryCamera()
                            }
                        },
                        modifier = Modifier.height(42.dp),
                    ) {
                        Text(
                            when {
                                ownerState.sourceMode == TelemetrySourceMode.SIMULATED -> "Camera off in simulation"
                                cameraState.phase == CameraPhase.FAILED || cameraState.phase == CameraPhase.INTERRUPTED -> "Retry camera"
                                ownerState.cameraDesired -> "Stop camera"
                                else -> "Retry camera"
                            },
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(androidx.compose.ui.graphics.Color.Black)
                        .border(1.dp, AppSurface, RoundedCornerShape(18.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (cameraState.player != null) {
                        CameraPlayer(cameraState.player!!, Modifier.fillMaxSize())
                    }
                    if (!cameraState.hasRenderedFrame || cameraState.phase != CameraPhase.PLAYING) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                when {
                                    cameraState.phase == CameraPhase.STOPPED -> "Camera disconnected"
                                    cameraState.phase == CameraPhase.CONNECTING -> "Opening validated TLS session…"
                                    cameraState.phase == CameraPhase.BUFFERING -> "Waiting for the first decoded frame…"
                                    cameraState.phase == CameraPhase.SUSPENDED -> "Camera paused in background"
                                    cameraState.phase == CameraPhase.FAILED && cameraState.hasRenderedFrame -> "Last decoded frame · playback failed"
                                    cameraState.phase == CameraPhase.FAILED -> "Camera playback failed"
                                    cameraState.phase == CameraPhase.INTERRUPTED -> "Last decoded frame · stream interrupted"
                                    cameraState.phase == CameraPhase.REBUFFERING -> "Last decoded frame · rebuffering"
                                    else -> "Camera is not advancing"
                                },
                                style = MaterialTheme.typography.titleLarge,
                                color = AppText,
                            )
                            if (cameraState.phase == CameraPhase.STOPPED) {
                                Text(
                                    "Enter the printer address, certificate serial and LAN access code.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = AppMuted,
                                )
                            }
                        }
                    }
                }

                TelemetryPanel(mqttState)

                Row(
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        mqttState.diagnostic ?: "MQTT: ${mqttState.phase.label()} · ${mqttState.source.label(mqttState.phase)}",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (mqttState.phase == MqttPhase.FAILED) AppError else AppMuted,
                        maxLines = 2,
                    )
                    Button(
                        onClick = {
                            if (ownerState.sourceMode == TelemetrySourceMode.SIMULATED && ownerState.mqttDesired) {
                                coordinator.stopSimulator()
                            } else if (mqttState.phase == MqttPhase.FAILED) {
                                coordinator.retryMqtt()
                            } else if (ownerState.mqttDesired) {
                                coordinator.stopMqtt()
                            } else if (ownerState.sourceMode == TelemetrySourceMode.SIMULATED) {
                                coordinator.startSimulator()
                            } else {
                                coordinator.retryMqtt()
                            }
                        },
                        modifier = Modifier.height(42.dp),
                    ) {
                        Text(
                            when {
                                ownerState.sourceMode == TelemetrySourceMode.SIMULATED && ownerState.mqttDesired -> "Stop simulation"
                                ownerState.sourceMode == TelemetrySourceMode.SIMULATED -> "Start simulation"
                                ownerState.mqttDesired && mqttState.phase == MqttPhase.FAILED -> "Retry MQTT"
                                ownerState.mqttDesired -> "Disconnect MQTT"
                                else -> "Retry MQTT"
                            },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().height(42.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    Text(
                        cameraState.resolution?.let { "Decoded size  $it" } ?: "Decoded size  —",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppMuted,
                    )
                    Text(
                        cameraState.firstFrameMillis?.let { "First frame  ${it} ms" } ?: "First frame  —",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppMuted,
                    )
                }

                if (!cameraState.diagnostic.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(AppSurface),
                    ) {
                        Text(
                            cameraState.diagnostic.orEmpty(),
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (cameraState.phase == CameraPhase.FAILED) AppError else AppText,
                            lineHeight = 20.sp,
                        )
                    }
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
            return "$raw  • SIMULATED${if (state.phase == MqttPhase.SIMULATED) "" else " (stopped)"}"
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

private fun CameraPhase.label(): String = when (this) {
    CameraPhase.STOPPED -> "Disconnected"
    CameraPhase.CONNECTING -> "Connecting"
    CameraPhase.BUFFERING -> "Buffering"
    CameraPhase.PLAYING -> "Playing"
    CameraPhase.REBUFFERING -> "Rebuffering"
    CameraPhase.INTERRUPTED -> "Interrupted"
    CameraPhase.FAILED -> "Connection failed"
    CameraPhase.SUSPENDED -> "Paused"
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
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean = true,
    secret: Boolean = false,
    focusRequester: FocusRequester,
    onDpadUp: (() -> Unit)? = null,
    onDpadDown: (() -> Unit)? = null,
    imeAction: ImeAction = ImeAction.Done,
    onImeNext: (() -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = AppMuted)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            modifier = Modifier
                .focusRequester(focusRequester)
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) {
                        false
                    } else {
                        val moveFocus = when (event.key) {
                            Key.DirectionUp -> onDpadUp
                            Key.DirectionDown -> onDpadDown
                            else -> null
                        }
                        if (moveFocus == null) {
                            false
                        } else {
                            moveFocus()
                            true
                        }
                    }
                }
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused }
                .clip(RoundedCornerShape(10.dp))
                .background(AppSurface)
                .border(
                    width = if (focused) 2.dp else 1.dp,
                    color = if (focused) BambuGreen else AppSurface,
                    shape = RoundedCornerShape(10.dp),
                )
                .padding(horizontal = 14.dp, vertical = 13.dp),
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = AppText),
            cursorBrush = SolidColor(BambuGreen),
            keyboardActions = KeyboardActions(
                onNext = { onImeNext?.invoke() },
            ),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (secret) KeyboardType.Password else KeyboardType.Ascii,
                imeAction = imeAction,
            ),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = AppMuted)
                    }
                    innerTextField()
                }
            },
        )
    }
}

@Composable
private fun StatusLabel(status: CameraPhase) {
    val color = when (status) {
        CameraPhase.STOPPED, CameraPhase.SUSPENDED -> AppMuted
        CameraPhase.CONNECTING, CameraPhase.BUFFERING, CameraPhase.REBUFFERING, CameraPhase.INTERRUPTED -> AppWarning
        CameraPhase.PLAYING -> BambuGreen
        CameraPhase.FAILED -> AppError
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(AppSurface),
    ) {
        Text(
            status.label(),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = color,
        )
    }
}

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@Composable
private fun CameraPlayer(player: ExoPlayer, modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            PlayerView(context).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                isFocusable = false
                isFocusableInTouchMode = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
        },
        update = { view ->
            view.player = player
            view.visibility = View.VISIBLE
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        },
        onRelease = { view -> view.player = null },
    )
}
