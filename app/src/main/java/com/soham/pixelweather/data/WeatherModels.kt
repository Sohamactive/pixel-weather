package com.soham.pixelweather.data

import com.soham.pixelweather.engine.PixelWeatherHour
import com.soham.pixelweather.engine.WeatherCondition
import kotlin.math.min

data class SavedCity(
    val id: String,
    val name: String,
    val admin1: String = "",
    val country: String = "",
    val lat: Double,
    val lon: Double,
    val isGps: Boolean = false
) {
    val displayLabel: String
        get() = if (isGps) "GPS • $name" else name

    val subtitle: String
        get() = listOf(admin1, country).filter { it.isNotBlank() }.joinToString(", ")
}

data class DailyForecast(
    val dateIso: String,
    val condition: WeatherCondition,
    val weatherCode: Int,
    val maxTempC: Double,
    val minTempC: Double,
    val precipProbMax: Int,
    val uvIndexMax: Double,
    val sunrise: String,
    val sunset: String
)

data class AirQuality(
    val usAqi: Int? = null,
    val europeanAqi: Int? = null,
    val pm25: Double? = null,
    val pm10: Double? = null
) {
    val hasReadings: Boolean
        get() = usAqi != null || europeanAqi != null || pm25 != null || pm10 != null

    fun aqiLabel(): String {
        val us = usAqi
        if (us != null) return "$us US"
        val eu = europeanAqi
        if (eu != null) return "$eu EU"
        return "--"
    }

    fun pm25Label(): String =
        pm25?.let { String.format(java.util.Locale.US, "%.1f µg", it) } ?: "--"

    fun category(): String {
        val us = usAqi
        if (us != null) {
            return when {
                us <= 50 -> "Good"
                us <= 100 -> "Moderate"
                us <= 150 -> "Sensitive"
                us <= 200 -> "Unhealthy"
                us <= 300 -> "Very unhealthy"
                else -> "Hazardous"
            }
        }
        val eu = europeanAqi ?: return "Unavailable"
        return when {
            eu <= 20 -> "Good"
            eu <= 40 -> "Fair"
            eu <= 60 -> "Moderate"
            eu <= 80 -> "Poor"
            eu <= 100 -> "Very poor"
            else -> "Extremely poor"
        }
    }
}

data class LiveSceneSlice(
    val hours: List<PixelWeatherHour>,
    val sunrise: String,
    val sunset: String,
    val hour: Double,
    val dayIndex: Int
)

data class WeatherForecast(
    val cityId: String,
    val cityName: String,
    val lat: Double,
    val lon: Double,
    val timezone: String,
    val currentHour: Double,
    val currentTempC: Double,
    val currentWindKmh: Double,
    val sunrise: String,
    val sunset: String,
    val hourlyC: List<PixelWeatherHour>,
    val daily: List<DailyForecast> = emptyList(),
    val fetchedAtMillis: Long,
    val airQuality: AirQuality? = null
) {
    fun tempInUnit(tempC: Double, useFahrenheit: Boolean): Double =
        if (useFahrenheit) tempC * 9.0 / 5.0 + 32.0 else tempC

    fun hourlyInUnit(useFahrenheit: Boolean): List<PixelWeatherHour> =
        if (!useFahrenheit) hourlyC
        else hourlyC.map {
            it.copy(
                temp = it.temp * 9.0 / 5.0 + 32.0,
                feelsLike = it.feelsLike * 9.0 / 5.0 + 32.0
            )
        }

    fun highTemp(useFahrenheit: Boolean): Double {
        val raw = liveDaily()?.maxTempC ?: hourlyC.maxOfOrNull { it.temp } ?: currentTempC
        return tempInUnit(raw, useFahrenheit)
    }

    fun lowTemp(useFahrenheit: Boolean): Double {
        val raw = liveDaily()?.minTempC ?: hourlyC.minOfOrNull { it.temp } ?: currentTempC
        return tempInUnit(raw, useFahrenheit)
    }

    /**
     * Hours elapsed on the cached timeline. Unlike a `% 24` wrap, this keeps
     * advancing into tomorrow's hours when a 48-hour cache is available.
     */
    fun liveHourNow(nowMillis: Long = System.currentTimeMillis()): Double {
        if (fetchedAtMillis <= 0L) return currentHour
        val elapsedHours = ((nowMillis - fetchedAtMillis).coerceAtLeast(0L)) / 3_600_000.0
        val raw = currentHour + elapsedHours
        val maxH = (hourlyC.size - 1).coerceAtLeast(0).toDouble()
        return if (hourlyC.size > 25) raw.coerceIn(0.0, maxH) else (raw % 24.0 + 24.0) % 24.0
    }

    fun liveDaily(nowMillis: Long = System.currentTimeMillis()): DailyForecast? {
        val slice = liveScene(useFahrenheit = false, nowMillis = nowMillis)
        return daily.getOrNull(slice.dayIndex) ?: daily.firstOrNull()
    }

    fun liveScene(
        useFahrenheit: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
        hourOverride: Double? = null
    ): LiveSceneSlice {
        val hourly = hourlyInUnit(useFahrenheit)
        if (hourly.isEmpty()) {
            return LiveSceneSlice(listOf(PixelWeatherHour(currentTempC)), sunrise, sunset, currentHour, 0)
        }
        val liveNow = liveHourNow(nowMillis)
        val live = if (hourOverride != null) {
            val dayIndexNow = if (hourly.size > 25) (liveNow / 24.0).toInt().coerceAtLeast(0) else 0
            dayIndexNow * 24.0 + hourOverride
        } else liveNow
        if (hourly.size <= 25) {
            val h = ((live % 24.0) + 24.0) % 24.0
            return LiveSceneSlice(hourly.take(25), sunrise, sunset, h.coerceIn(0.0, 23.95), 0)
        }
        val maxH = (hourly.size - 1).toDouble()
        val clamped = live.coerceIn(0.0, maxH)
        val dayIndex = (clamped / 24.0).toInt().coerceAtLeast(0)
        val start = (dayIndex * 24).coerceAtMost(hourly.lastIndex)
        val end = min(hourly.size, start + 25)
        val slice = hourly.subList(start, end).ifEmpty { hourly.take(25) }
        val day = daily.getOrNull(dayIndex)
        val hourInDay = (clamped - start).coerceIn(0.0, (slice.size - 1).coerceAtLeast(0).toDouble())
        return LiveSceneSlice(
            hours = slice,
            sunrise = day?.sunrise ?: sunrise,
            sunset = day?.sunset ?: sunset,
            hour = hourInDay,
            dayIndex = dayIndex
        )
    }

    fun isStale(nowMillis: Long = System.currentTimeMillis(), maxAgeMs: Long = 3 * 60 * 60 * 1000L): Boolean {
        if (fetchedAtMillis <= 0L) return true
        return nowMillis - fetchedAtMillis > maxAgeMs
    }
}

enum class CornerStyle(val key: String, val dpRadius: Float) {
    SHARP("sharp", 4f),
    MEDIUM("medium", 16f),
    ROUNDED("rounded", 26f);

    companion object {
        fun fromKey(k: String?): CornerStyle = entries.firstOrNull { it.key == k } ?: MEDIUM
    }
}

enum class PixelScale(val key: String) {
    CRISP("crisp"),
    CHUNKY("chunky");

    companion object {
        fun fromKey(k: String?): PixelScale = entries.firstOrNull { it.key == k } ?: CRISP
    }
}

data class WidgetConfig(
    val appWidgetId: Int,
    val cityId: String = GPS_CITY_ID,
    val useFahrenheit: Boolean = false,
    val use24h: Boolean = false,
    val showGround: Boolean = true,
    val animatedWidget: Boolean = true,
    val showBarStrip: Boolean = false,
    val showHourlyStrip: Boolean = false,
    val showHiLoWind: Boolean = false,
    val showTimeBadge: Boolean = false,
    val showCityCondition: Boolean = true,
    val showTemperature: Boolean = true,
    val showFeelsLike: Boolean = false,
    val showHiLo: Boolean = false,
    val showWind: Boolean = false,
    val showHumidity: Boolean = false,
    val showRainChance: Boolean = false,
    val showAqi: Boolean = false,
    val showLocalTime: Boolean = false,
    val cornerStyle: CornerStyle = CornerStyle.MEDIUM,
    val pixelScale: PixelScale = PixelScale.CRISP,
    val refreshMinutes: Int = 15,
    val paletteTheme: PaletteTheme = PaletteTheme.DYNAMIC_SKY
) {
    companion object {
        const val GPS_CITY_ID = "gps"
    }
}

data class GlobalSettings(
    val activeCityId: String = "bangalore",
    val useFahrenheit: Boolean = false,
    val use24h: Boolean = false,
    val showGround: Boolean = true,
    val paletteTheme: PaletteTheme = PaletteTheme.DYNAMIC_SKY,
    val showCityCondition: Boolean = true,
    val showTemperature: Boolean = true,
    val showFeelsLike: Boolean = false,
    val showHiLo: Boolean = false,
    val showWind: Boolean = false,
    val showHumidity: Boolean = false,
    val showRainChance: Boolean = false,
    val showAqi: Boolean = false,
    val showLocalTime: Boolean = false
)
