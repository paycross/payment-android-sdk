package com.paycross.sdk.internal.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class DefaultPaletteContrastTest {

    @Test
    fun `the default colours keep their contrast in light and dark`() {
        listOf(false, true).forEach { systemDark ->
            val name = if (systemDark) "dark" else "light"
            val scheme = AppearanceResolver.resolve(null, null, systemDark).colorScheme
            listOf(
                Triple("onSurface on surface", Pair(scheme.onSurface, scheme.surface), 4.5),
                Triple("onSurfaceVariant on surface", Pair(scheme.onSurfaceVariant, scheme.surface), 4.5),
                Triple("error on surface", Pair(scheme.error, scheme.surface), 4.5),
                Triple("onPrimary on primary", Pair(scheme.onPrimary, scheme.primary), 4.5),
                Triple("outline on surface", Pair(scheme.outline, scheme.surface), 3.0),
                Triple("primary on surface", Pair(scheme.primary, scheme.surface), 3.0),
                Triple("error on surface", Pair(scheme.error, scheme.surface), 3.0)
            ).forEach { (pair, colours, minimum) ->
                val ratio = contrast(colours.first, colours.second)
                assertTrue(
                    "$pair in the $name scheme: ${"%.2f".format(ratio)} is under $minimum",
                    ratio >= minimum
                )
            }
        }
    }

    private fun contrast(first: Color, second: Color): Double {
        val lighter = max(first.luminance(), second.luminance()).toDouble()
        val darker = min(first.luminance(), second.luminance()).toDouble()
        return (lighter + 0.05) / (darker + 0.05)
    }
}
