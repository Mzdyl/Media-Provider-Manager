package me.gm.cleaner.plugin.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class ThemeTokensTest {

    @Test
    fun lightAndDarkSurfaceContainersUseCoolBlueSlatePalette() {
        val surfaceTokens = listOf(
            LightColorScheme.surfaceDim,
            LightColorScheme.surfaceBright,
            LightColorScheme.surfaceContainerLowest,
            LightColorScheme.surfaceContainerLow,
            LightColorScheme.surfaceContainer,
            LightColorScheme.surfaceContainerHigh,
            LightColorScheme.surfaceContainerHighest,
            LightColorScheme.outlineVariant,
            DarkColorScheme.surfaceDim,
            DarkColorScheme.surfaceBright,
            DarkColorScheme.surfaceContainerLowest,
            DarkColorScheme.surfaceContainerLow,
            DarkColorScheme.surfaceContainer,
            DarkColorScheme.surfaceContainerHigh,
            DarkColorScheme.surfaceContainerHighest,
            DarkColorScheme.outlineVariant,
        )

        surfaceTokens.forEach { color ->
            assertTrue(
                "Expected cool blue-slate tone (blue >= red and green >= red), got $color",
                color.blue >= color.red && color.green >= color.red,
            )
        }
    }

    @Test
    fun lightOperationAndBadgeColorsMeetWcagAaContrast() {
        val cardSurface = LightColorScheme.surfaceContainerHigh
        assertContrastAtLeast("Light query", LightColorScheme.primary, cardSurface, 4.5)
        assertContrastAtLeast("Light insert", LightSemanticColors.insertOperation, cardSurface, 4.5)
        assertContrastAtLeast("Light delete", LightSemanticColors.deleteOperation, cardSurface, 4.5)
        assertContrastAtLeast("Light onSurface", LightColorScheme.onSurface, cardSurface, 4.5)
        assertContrastAtLeast("Light onSurfaceVariant", LightColorScheme.onSurfaceVariant, cardSurface, 4.5)
        assertContrastAtLeast(
            "Light always-on badge",
            LightColorScheme.onSecondaryContainer,
            LightColorScheme.secondaryContainer,
            4.5,
        )
    }

    @Test
    fun darkOperationAndBadgeColorsMeetWcagAaContrast() {
        val cardSurface = DarkColorScheme.surfaceContainerHigh
        assertContrastAtLeast("Dark query", DarkColorScheme.primary, cardSurface, 4.5)
        assertContrastAtLeast("Dark insert", DarkSemanticColors.insertOperation, cardSurface, 4.5)
        assertContrastAtLeast("Dark delete", DarkSemanticColors.deleteOperation, cardSurface, 4.5)
        assertContrastAtLeast("Dark onSurface", DarkColorScheme.onSurface, cardSurface, 4.5)
        assertContrastAtLeast("Dark onSurfaceVariant", DarkColorScheme.onSurfaceVariant, cardSurface, 4.5)
        assertContrastAtLeast(
            "Dark always-on badge",
            DarkColorScheme.onSecondaryContainer,
            DarkColorScheme.secondaryContainer,
            4.5,
        )
    }

    private fun assertContrastAtLeast(label: String, fg: Color, bg: Color, minRatio: Double) {
        val ratio = contrastRatio(fg, bg)
        assertTrue("$label contrast ratio was $ratio, expected >= $minRatio", ratio >= minRatio)
    }

    private fun contrastRatio(c1: Color, c2: Color): Double {
        val l1 = relativeLuminance(c1)
        val l2 = relativeLuminance(c2)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun relativeLuminance(color: Color): Double {
        fun linearize(channel: Float): Double {
            val c = channel.toDouble()
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)
    }
}
