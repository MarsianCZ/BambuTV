package cz.marsian.bambutv.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import cz.marsian.bambutv.AppError
import cz.marsian.bambutv.AppMuted
import cz.marsian.bambutv.AppSurface
import cz.marsian.bambutv.AppText
import cz.marsian.bambutv.CinemaTheme
import java.io.IOException
import kotlinx.coroutines.launch

@Composable
internal fun AppearanceSection(theme: CinemaTheme, selectTheme: suspend (CinemaTheme) -> Unit) {
    val opener = remember { FocusRequester() }
    var open by remember { mutableStateOf(false) }
    var restoreFocus by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var saveError by remember { mutableStateOf(false) }
    LaunchedEffect(open) {
        if (!open && restoreFocus) {
            opener.requestFocus()
            restoreFocus = false
        }
    }
    Button(
        onClick = {
            saveError = false
            open = true
        },
        modifier = Modifier.fillMaxWidth().focusRequester(opener),
    ) {
        Text("Appearance · ${theme.label}")
    }
    if (open) {
        val selectedFocus = remember { FocusRequester() }
        val close = {
            restoreFocus = true
            open = false
        }
        // Keep initial focus anchored to the selection at entry while previews are applied.
        val themeOnEntry = remember { theme }
        Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Column(
                Modifier.padding(horizontal = 32.dp).background(AppSurface, RoundedCornerShape(14.dp))
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("Appearance", color = AppText, style = MaterialTheme.typography.headlineSmall)
                Text("Color theme · ${theme.label}", color = AppMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (option in CinemaTheme.entries) {
                        Button(
                            modifier = if (option == themeOnEntry) Modifier.focusRequester(selectedFocus) else Modifier,
                            onClick = {
                                scope.launch {
                                    try {
                                        selectTheme(option)
                                        saveError = false
                                    } catch (_: IOException) {
                                        saveError = true
                                    }
                                }
                            },
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Row(Modifier.padding(vertical = 6.dp)) {
                                    for (color in listOf(option.background, option.surface, option.accent)) {
                                        Box(Modifier.size(16.dp).background(color))
                                    }
                                }
                                Text(option.label)
                            }
                        }
                    }
                }
                if (saveError) Text("Could not save the color theme. Select a theme to retry.", color = AppError)
                Button(onClick = close) { Text("Done") }
            }
            LaunchedEffect(Unit) { selectedFocus.requestFocus() }
        }
    }
}
