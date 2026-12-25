package com.soham.pixelweather.data

import com.soham.pixelweather.engine.PixelWeatherEngine

/**
 * Optional 4-ink palettes applied after the original OKLab sky interpolation.
 * Dynamic Sky keeps the chatcn time-of-day inks; the retro themes remap the same
 * 4 dither indices so widgets and the in-app view stay on the existing engine.
 */
enum class PaletteTheme(val key: String, val label: String) {
    DYNAMIC_SKY("dynamic", "Dynamic Sky"),
    GAME_BOY("gameboy", "Game Boy DMG"),
    AMBER_CRT("amber", "Amber CRT"),
    EINK_MONO("eink", "E-Ink Mono");

    companion object {
        fun fromKey(k: String?): PaletteTheme = entries.firstOrNull { it.key == k } ?: DYNAMIC_SKY
    }

    /** Six ARGB colors: ink0..ink3, ground, shadow. Null for Dynamic Sky. */
    fun fixedInks(): IntArray? = when (this) {
        DYNAMIC_SKY -> null
        GAME_BOY -> intArrayOf(
            0xFF0F380F.toInt(),
            0xFF306230.toInt(),
            0xFF8BAC0F.toInt(),
            0xFF9BBC0F.toInt(),
            0xFF0F380F.toInt(),
            0xFF082408.toInt()
        )
        AMBER_CRT -> intArrayOf(
            0xFF1A0C00.toInt(),
            0xFF7A3E00.toInt(),
            0xFFFFB000.toInt(),
            0xFFFFE6A8.toInt(),
            0xFF140800.toInt(),
            0xFF0A0400.toInt()
        )
        EINK_MONO -> intArrayOf(
            0xFF1C1C1C.toInt(),
            0xFF5C5C5C.toInt(),
            0xFFB8B8B4.toInt(),
            0xFFF4F1E8.toInt(),
            0xFF2A2A28.toInt(),
            0xFF111110.toInt()
        )
    }
}

fun PixelWeatherEngine.Palette.withTheme(theme: PaletteTheme): PixelWeatherEngine.Palette {
    val inks = theme.fixedInks() ?: return this
    return PixelWeatherEngine.Palette(
        a = inks,
        b = inks,
        wave = 1.0,
        mix = inks.copyOf(5),
        tone = tone
    )
}
