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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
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
import tv.bambutv.data.camera.BambuTlsSocketFactory
import tv.bambutv.data.camera.CameraEndpoint
import tv.bambutv.data.camera.sanitizeCameraError
import tv.bambutv.data.printer.MqttPhase
import tv.bambutv.data.printer.MqttSessionState
import tv.bambutv.data.printer.PrinterMqttSession
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException

private enum class PlaybackStatus(val label: String) {
    DISCONNECTED("Disconnected"),
    CONNECTING("Connecting"),
    BUFFERING("Buffering"),
    PLAYING("Playing"),
    FAILED("Connection failed"),
}

@Composable
fun CameraProofScreen() {
    val context = LocalContext.current
    val hostFocusRequester = remember { FocusRequester() }
    val serialFocusRequester = remember { FocusRequester() }
    val accessCodeFocusRequester = remember { FocusRequester() }
    val connectFocusRequester = remember { FocusRequester() }
    val simulatorFocusRequester = remember { FocusRequester() }
    var host by remember { mutableStateOf("") }
    var serial by remember { mutableStateOf("") }
    var accessCode by remember { mutableStateOf("") }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var status by remember { mutableStateOf(PlaybackStatus.DISCONNECTED) }
    var diagnostic by remember { mutableStateOf<String?>(null) }
    var resolution by remember { mutableStateOf<String?>(null) }
    var firstFrameMs by remember { mutableStateOf<Long?>(null) }
    var firstFrameRendered by remember { mutableStateOf(false) }
    var connectionStartedAt by remember { mutableStateOf(0L) }
    val mqttSession = remember(context) { PrinterMqttSession(context.applicationContext) }
    val mqttState by mqttSession.state.collectAsState()

    DisposableEffect(mqttSession) {
        onDispose { mqttSession.close() }
    }

    val latestPlayer = rememberUpdatedState(player)
    DisposableEffect(Unit) {
        onDispose { latestPlayer.value?.release() }
    }

    fun disconnect() {
        player?.release()
        player = null
        mqttSession.disconnect()
        status = PlaybackStatus.DISCONNECTED
        diagnostic = null
        resolution = null
        firstFrameMs = null
        firstFrameRendered = false
    }

    fun connect() {
        player?.release()
        player = null
        firstFrameRendered = false
        firstFrameMs = null
        resolution = null
        diagnostic = null

        val connectionSecrets = listOf(accessCode, serial)
        val endpoint = try {
            CameraEndpoint.create(host, serial, accessCode)
        } catch (error: IllegalArgumentException) {
            status = PlaybackStatus.FAILED
            diagnostic = error.message
            return
        }

        mqttSession.connect(host, serial, accessCode)

        status = PlaybackStatus.CONNECTING
        connectionStartedAt = android.os.SystemClock.elapsedRealtime()
        try {
            val socketFactory = BambuTlsSocketFactory(
                context = context.applicationContext,
                destinationHost = endpoint.destinationHost,
                expectedIdentity = endpoint.deviceIdentity,
            )
            val mediaSource = RtspMediaSource.Factory()
                .setForceUseRtpTcp(true)
                .setSocketFactory(socketFactory)
                .createMediaSource(MediaItem.fromUri(endpoint.mediaUri()))
            val nextPlayer = ExoPlayer.Builder(context.applicationContext).build()
            nextPlayer.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_BUFFERING && !firstFrameRendered) {
                        status = PlaybackStatus.BUFFERING
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying && firstFrameRendered) status = PlaybackStatus.PLAYING
                }

                override fun onRenderedFirstFrame() {
                    firstFrameRendered = true
                    firstFrameMs = android.os.SystemClock.elapsedRealtime() - connectionStartedAt
                    status = PlaybackStatus.PLAYING
                }

                override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                    if (videoSize.width > 0 && videoSize.height > 0) {
                        resolution = "${videoSize.width} × ${videoSize.height}"
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    status = PlaybackStatus.FAILED
                    diagnostic = playbackDiagnostic(error, connectionSecrets)
                }
            })
            player = nextPlayer
            nextPlayer.setMediaSource(mediaSource)
            nextPlayer.prepare()
            nextPlayer.playWhenReady = true
        } catch (error: Exception) {
            status = PlaybackStatus.FAILED
            diagnostic = sanitizeCameraError(error.message, listOf(accessCode, serial))
                .ifBlank { "Could not create the secure camera connection." }
        }
    }

    val cameraActive = status == PlaybackStatus.CONNECTING ||
        status == PlaybackStatus.BUFFERING || status == PlaybackStatus.PLAYING
    val mqttActive = mqttState.phase in setOf(
        MqttPhase.CONNECTING, MqttPhase.SUBSCRIBING, MqttPhase.WAITING_FOR_DATA,
        MqttPhase.LIVE, MqttPhase.STALE, MqttPhase.RECONNECTING,
    )
    val active = cameraActive || mqttActive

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
                    secret = true,
                    focusRequester = accessCodeFocusRequester,
                    onDpadUp = { serialFocusRequester.requestFocus() },
                    onDpadDown = { connectFocusRequester.requestFocus() },
                )

                Button(
                    onClick = { if (active) disconnect() else connect() },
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
                        if (mqttState.simulated) mqttSession.disconnect() else mqttSession.startSimulator()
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
                    Text(if (mqttState.simulated) "Stop simulation" else "Try simulated telemetry")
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
                    StatusLabel(status)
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
                    if (player != null) {
                        CameraPlayer(player!!, Modifier.fillMaxSize())
                    }
                    if (!firstFrameRendered) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                when (status) {
                                    PlaybackStatus.DISCONNECTED -> "Camera disconnected"
                                    PlaybackStatus.CONNECTING -> "Opening validated TLS session…"
                                    PlaybackStatus.BUFFERING -> "Waiting for the first decoded frame…"
                                    PlaybackStatus.PLAYING -> "Waiting for video…"
                                    PlaybackStatus.FAILED -> "Camera playback failed"
                                },
                                style = MaterialTheme.typography.titleLarge,
                                color = AppText,
                            )
                            if (status == PlaybackStatus.DISCONNECTED) {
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
                        mqttState.diagnostic ?: "MQTT: ${mqttState.phase.label()}",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (mqttState.phase == MqttPhase.FAILED) AppError else AppMuted,
                        maxLines = 2,
                    )
                    Button(
                        onClick = {
                            if (mqttActive) mqttSession.disconnect()
                            else if (mqttState.simulated) mqttSession.disconnect()
                            else mqttSession.connect(host, serial, accessCode)
                        },
                        modifier = Modifier.height(42.dp),
                    ) {
                        Text(
                            when {
                                mqttActive -> "Disconnect MQTT"
                                mqttState.simulated -> "Stop simulation"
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
                        resolution?.let { "Decoded size  $it" } ?: "Decoded size  —",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppMuted,
                    )
                    Text(
                        firstFrameMs?.let { "First frame  ${it} ms" } ?: "First frame  —",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppMuted,
                    )
                }

                if (!diagnostic.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(AppSurface),
                    ) {
                        Text(
                            diagnostic.orEmpty(),
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (status == PlaybackStatus.FAILED) AppError else AppText,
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
        if (raw == null) return "—"
        if (state.simulated) return "$raw  • SIMULATED"
        return if (state.isFieldLive(field)) raw else "$raw  • stale"
    }
    fun layerValue(): String {
        val current = state.telemetry.job.currentLayer
        val total = state.telemetry.job.totalLayers
        if (current == null && total == null) return "—"
        val raw = "${current ?: "—"} / ${total ?: "—"}"
        return value("layer", raw)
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
private fun StatusLabel(status: PlaybackStatus) {
    val color = when (status) {
        PlaybackStatus.DISCONNECTED -> AppMuted
        PlaybackStatus.CONNECTING, PlaybackStatus.BUFFERING -> AppWarning
        PlaybackStatus.PLAYING -> BambuGreen
        PlaybackStatus.FAILED -> AppError
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(AppSurface),
    ) {
        Text(
            status.label,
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
    )
}

private fun playbackDiagnostic(error: PlaybackException, secrets: Collection<String>): String {
    val causes = generateSequence(error as Throwable?) { it.cause }.take(8).toList()
    if (causes.any { it is SSLHandshakeException || it is CertificateException }) {
        val tlsDetails = causes.mapNotNull { it.message }.joinToString(" ").lowercase()
        return when {
            "printer certificate identity does not match" in tlsDetails ||
                "subject alternative" in tlsDetails || "hostname" in tlsDetails ->
                "TLS rejected the printer identity. Check that the entered serial matches the printer certificate."
            "trust anchor" in tlsDetails || "certification path" in tlsDetails || "issuer" in tlsDetails ->
                "TLS could not validate the certificate chain with the bundled Bambu CA certificates."
            "expired" in tlsDetails || "not yet valid" in tlsDetails ->
                "TLS rejected the printer certificate because its validity period does not include the current date."
            else ->
                "TLS validation failed. Check the Bambu CA chain and that the entered serial matches the printer certificate."
        }
    }
    if (causes.any { it.message.orEmpty().contains("401") }) {
        return "The printer rejected the LAN access code during RTSP Digest authentication."
    }
    if (causes.any { it.message.orEmpty().contains("461") }) {
        return "The printer did not accept interleaved RTP over TCP."
    }
    if (causes.any { it is ParserException }) {
        return "Media3 could not parse the RTSP/SDP stream. H.264 playback requires SPS/PPS data in the SDP fmtp attribute."
    }

    val details = sanitizeCameraError(causes.mapNotNull { it.message }.joinToString(" — "), secrets)
    return if (details.isBlank()) {
        "Camera playback failed. Check network access, the access code and the printer stream."
    } else {
        "Camera playback failed. $details"
    }
}
