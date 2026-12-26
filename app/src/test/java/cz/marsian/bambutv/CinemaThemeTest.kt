package cz.marsian.bambutv

import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaThemeTest {
    @Test
    fun savedThemeKeysRoundTripAndMissingOrUnknownThemesUseCopper() {
        assertEquals(CinemaTheme.COPPER, CinemaTheme.fromStorage(null))
        assertEquals(CinemaTheme.COPPER, CinemaTheme.fromStorage("unknown-theme"))
        assertEquals(CinemaTheme.entries.size, CinemaTheme.entries.map { it.storageKey }.distinct().size)
        CinemaTheme.entries.forEach { assertEquals(it, CinemaTheme.fromStorage(it.storageKey)) }
    }

    @Test
    fun accentsHaveEnoughContrastOnBackgroundAndSurface() {
        for (theme in CinemaTheme.entries) {
            for (shade in listOf(theme.background, theme.surface)) {
                val contrast = (theme.accent.luminance() + .05f) / (shade.luminance() + .05f)
                assertTrue("${theme.label} accent contrast was $contrast", contrast >= 4.5f)
            }
        }
    }
}
