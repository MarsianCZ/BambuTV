package cz.marsian.bambutv.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import cz.marsian.bambutv.AppBackground
import cz.marsian.bambutv.AppMuted
import cz.marsian.bambutv.AppText
import cz.marsian.bambutv.AppWarning
import cz.marsian.bambutv.BambuGreen
import cz.marsian.bambutv.data.camera.CameraSessionState
import cz.marsian.bambutv.data.session.PrinterSessionOwnerState
import cz.marsian.bambutv.presentation.camera.CameraPreview

internal data class PictureInPictureStatus(
    val printer: String,
    val progress: String,
    val finish: String,
    val alert: String?,
)

internal fun DashboardState.pictureInPictureStatus() = PictureInPictureStatus(
    printer = printer.takeUnless { it == "—" } ?: "State unavailable",
    progress = if (progressPercent == null) "Progress unavailable" else progress,
    finish = completion?.let { "Finish ${finishTime(it)}" } ?: "Finish unavailable",
    alert = alert?.substringBefore(" · "),
)

/** A separate compact presentation of the same session, with no focusable in-window controls. */
@Composable
internal fun PictureInPictureScreen(
    camera: CameraSessionState,
    owner: PrinterSessionOwnerState,
    state: DashboardState,
) {
    val status = state.pictureInPictureStatus()
    BoxWithConstraints(Modifier.fillMaxSize().background(AppBackground)) {
        val fontSize = (maxWidth.value / 15f).coerceIn(12f, 22f).sp
        val labelStyle = MaterialTheme.typography.bodySmall.copy(fontSize = fontSize, lineHeight = fontSize * 1.15f)
        Column(Modifier.fillMaxSize()) {
            CameraPreview(camera, owner, Modifier.weight(1f).fillMaxWidth(), compact = true)
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 3.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    status.printer,
                    color = if (status.alert != null) AppWarning else AppText,
                    style = labelStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    status.progress,
                    color = if (state.progressFresh) BambuGreen else AppMuted,
                    style = labelStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    status.finish,
                    color = AppText,
                    style = labelStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                status.alert?.let { alert ->
                    Text(
                        alert,
                        color = AppWarning,
                        style = labelStyle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
