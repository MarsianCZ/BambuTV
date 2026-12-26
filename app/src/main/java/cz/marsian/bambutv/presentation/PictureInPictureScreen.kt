package cz.marsian.bambutv.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import cz.marsian.bambutv.AppBackground
import cz.marsian.bambutv.AppText
import cz.marsian.bambutv.AppWarning
import cz.marsian.bambutv.AppAccent
import cz.marsian.bambutv.data.camera.CameraSessionState
import cz.marsian.bambutv.data.session.PrinterSessionOwnerState
import cz.marsian.bambutv.presentation.camera.CameraPreview

internal data class PictureInPictureStatus(
    val printer: String,
    val progress: String,
    val remaining: String,
    val warning: Boolean,
)

internal fun DashboardState.pictureInPictureStatus() = PictureInPictureStatus(
    printer = printer.compactReading(),
    progress = progress.compactReading(),
    remaining = remaining.compactReading(),
    warning = alert != null,
)

private fun String.compactReading(): String = when {
    this == "—" -> "Unavailable"
    endsWith(" · stale") -> removeSuffix(" · stale") + " (stale)"
    else -> this
}

/** A separate compact presentation of the same session, with no focusable in-window controls. */
@Composable
internal fun PictureInPictureScreen(
    camera: CameraSessionState,
    owner: PrinterSessionOwnerState,
    state: DashboardState,
) {
    val status = state.pictureInPictureStatus()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        CameraPreview(camera, owner, Modifier.fillMaxSize(), compact = true)
        val maxFontSize = minOf(maxWidth.value / 14f, maxHeight.value / 7f).coerceIn(8f, 17f).sp
        val progressColor = if (state.progressFresh) AppAccent else AppText
        val telemetry = buildAnnotatedString {
            if (status.warning) {
                withStyle(SpanStyle(color = AppWarning)) { append("⚠ ${status.printer}") }
            } else {
                append(status.printer)
            }
            append(" · ")
            withStyle(SpanStyle(color = progressColor)) {
                append(status.progress)
            }
            append(" · ${status.remaining}")
        }
        BasicText(
            text = telemetry,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(AppBackground.copy(alpha = 0.94f))
                .padding(horizontal = 6.dp, vertical = 3.dp),
            style = MaterialTheme.typography.bodySmall.copy(
                color = AppText,
                lineHeight = 1.15.em,
                textAlign = TextAlign.Center,
            ),
            autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = maxFontSize),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
