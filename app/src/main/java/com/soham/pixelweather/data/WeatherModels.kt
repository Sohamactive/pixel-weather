package com.soham.pixelweather.data

import com.soham.pixelweather.engine.PixelWeatherHour
import com.soham.pixelweather.engine.WeatherCondition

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
    val fetchedAtMillis: Long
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
        val raw = daily.firstOrNull()?.maxTempC ?: hourlyC.maxOfOrNull { it.temp } ?: currentTempC
        return tempInUnit(raw, useFahrenheit)
    }

    fun lowTemp(useFahrenheit: Boolean): Double {
        val raw = daily.firstOrNull()?.minTempC ?: hourlyC.minOfOrNull { it.temp } ?: currentTempC
        return tempInUnit(raw, useFahrenheit)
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
    val showHourlyStrip: Boolean = false,
    val showHiLoWind: Boolean = false,
    val showTimeBadge: Boolean = false,
    val cornerStyle: CornerStyle = CornerStyle.MEDIUM,
    val pixelScale: PixelScale = PixelScale.CRISP,
    val refreshMinutes: Int = 30
) {
    companion object {
        const val GPS_CITY_ID = "gps"
    }
}

data class GlobalSettings(
    val activeCityId: String = "bangalore",
    val useFahrenheit: Boolean = false,
    val use24h: Boolean = false,
    val showGround: Boolean = true
)
