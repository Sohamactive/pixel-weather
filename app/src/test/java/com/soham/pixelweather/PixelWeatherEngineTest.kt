package com.soham.pixelweather

import com.soham.pixelweather.data.WeatherRepository
import com.soham.pixelweather.data.WidgetConfig
import com.soham.pixelweather.engine.PixelWeatherEngine
import com.soham.pixelweather.engine.PixelWeatherHour
import com.soham.pixelweather.engine.PixelWeatherRenderer
import com.soham.pixelweather.engine.SceneState
import com.soham.pixelweather.engine.WeatherCondition
import org.junit.Assert.*
import org.junit.Test

class PixelWeatherEngineTest {

    @Test
    fun wmoWeatherCodeMappingMatchesOriginal() {
        assertEquals(WeatherCondition.CLEAR to 1.0, PixelWeatherEngine.fromWeatherCode(0))
        assertEquals(WeatherCondition.PARTLY_CLOUDY to 1.0, PixelWeatherEngine.fromWeatherCode(2))
        assertEquals(WeatherCondition.CLOUDY to 1.0, PixelWeatherEngine.fromWeatherCode(3))
        assertEquals(WeatherCondition.FOG to 1.0, PixelWeatherEngine.fromWeatherCode(45))
        assertEquals(WeatherCondition.RAIN to 0.2, PixelWeatherEngine.fromWeatherCode(51))
        assertEquals(WeatherCondition.RAIN to 0.7, PixelWeatherEngine.fromWeatherCode(63))
        assertEquals(WeatherCondition.RAIN to 1.0, PixelWeatherEngine.fromWeatherCode(65))
        assertEquals(WeatherCondition.SNOW to 0.7, PixelWeatherEngine.fromWeatherCode(73))
        assertEquals(WeatherCondition.RAIN to 0.75, PixelWeatherEngine.fromWeatherCode(81))
        assertEquals(WeatherCondition.SNOW to 1.0, PixelWeatherEngine.fromWeatherCode(86))
        assertEquals(WeatherCondition.STORM to 0.8, PixelWeatherEngine.fromWeatherCode(95))
        assertEquals(WeatherCondition.STORM to 1.0, PixelWeatherEngine.fromWeatherCode(99))
    }

    @Test
    fun skyPaletteInterpolatesAcrossDayAndWeather() {
        val hours = List(24) { h ->
            val cond = if (h in 14..16) WeatherCondition.RAIN else WeatherCondition.CLEAR
            PixelWeatherHour(temp = 18.0 + (h % 12), condition = cond, intensity = 0.8)
        }
        val day = PixelWeatherEngine.createDay(hours, sunrise = "06:15", sunset = "18:45")
        val midnightPal = PixelWeatherEngine.paletteAt(day, 0.5)
        val noonPal = PixelWeatherEngine.paletteAt(day, 12.0)
        val rainPal = PixelWeatherEngine.paletteAt(day, 15.0)

        assertEquals(6, midnightPal.a.size)
        assertEquals(5, noonPal.mix.size)
        assertNotEquals(midnightPal.mix[1], noonPal.mix[1])
        assertNotEquals(noonPal.mix[1], rainPal.mix[1])
    }

    @Test
    fun openMeteoForecastDailyStatsAndReverseGeocodeParsing() {
        val temps = (0..23).map { 15.0 + it * 0.5 }.joinToString(",")
        val feels = (0..23).map { 14.5 + it * 0.5 }.joinToString(",")
        val hums = (0..23).map { 60 + (it % 10) }.joinToString(",")
        val precs = (0..23).map { if (it in 14..16) 75 else 10 }.joinToString(",")
        val codes = (0..23).map { if (it in 14..16) 63 else if (it == 18) 95 else 0 }.joinToString(",")
        val winds = (0..23).map { 12.5 }.joinToString(",")
        val forecastJson = """
            {
              "timezone": "Asia/Kolkata",
              "current": { "time": "2026-12-24T14:30", "temperature_2m": 22.4, "weather_code": 63, "wind_speed_10m": 14.2 },
              "hourly": {
                "temperature_2m": [$temps],
                "apparent_temperature": [$feels],
                "relative_humidity_2m": [$hums],
                "precipitation_probability": [$precs],
                "weather_code": [$codes],
                "wind_speed_10m": [$winds]
              },
              "daily": {
                "time": ["2026-12-24", "2026-12-25", "2026-12-26"],
                "weather_code": [45, 0, 61],
                "temperature_2m_max": [21.0, 23.0, 19.5],
                "temperature_2m_min": [10.0, 11.5, 9.0],
                "precipitation_probability_max": [15, 5, 65],
                "uv_index_max": [4.2, 5.1, 3.0],
                "sunrise": ["2026-12-24T07:18", "2026-12-25T07:18", "2026-12-26T07:19"],
                "sunset": ["2026-12-24T17:28", "2026-12-25T17:29", "2026-12-26T17:29"]
              }
            }
        """.trimIndent()

        val fc = WeatherRepository.parseForecastJson(forecastJson, "gps", "Phagwara", 31.22, 75.77, 123456L)
        assertEquals("Phagwara", fc.cityName)
        assertEquals(24, fc.hourlyC.size)
        assertEquals(75, fc.hourlyC[15].precipProb)
        assertEquals(65, fc.hourlyC[15].humidity)
        assertEquals(3, fc.daily.size)
        assertEquals(WeatherCondition.FOG, fc.daily[0].condition)
        assertEquals(21.0, fc.daily[0].maxTempC, 0.01)
        assertEquals(4.2, fc.daily[0].uvIndexMax, 0.01)

        val revJson = """{ "city": "Ludhiana", "locality": "Ludhiana", "principalSubdivision": "Punjab" }"""
        assertEquals("Ludhiana", WeatherRepository.parseReverseGeocodeCity(revJson))
    }

    @Test
    fun sceneRendererProducesCrispFourInkCard() {
        val hours = List(24) { h ->
            val cond = when (h % 4) {
                0 -> WeatherCondition.CLEAR
                1 -> WeatherCondition.RAIN
                2 -> WeatherCondition.SNOW
                else -> WeatherCondition.STORM
            }
            PixelWeatherHour(temp = 10.0 + h * 0.6, condition = cond, intensity = 0.85)
        }
        val day = PixelWeatherEngine.createDay(hours, "06:00", "18:30")
        val renderer = PixelWeatherEngine.SceneRenderer()

        for (h in doubleArrayOf(2.0, 7.0, 12.5, 18.5, 22.0)) {
            val pal = PixelWeatherEngine.paletteAt(day, h)
            renderer.render(day, pal, SceneState(h = h, t = 1.5, rainT = 1.5, flash = 0.0, bolt = h == 18.5))
            PixelWeatherEngine.drawTemperature(renderer.idx, day.temp(h))
            PixelWeatherEngine.drawStrip(renderer.idx, day, h)
            val argb = PixelWeatherEngine.colorizeCard(renderer.idx, day, h, pal)
            assertEquals(PixelWeatherEngine.CW * PixelWeatherEngine.CH, argb.size)
            assertTrue(argb.toSet().size >= 3)
        }
    }

    @Test
    fun v12MinimalDefaultsAndZeroCropLayoutMetrics() {
        val defCfg = WidgetConfig(appWidgetId = 42)
        assertFalse(defCfg.showHourlyStrip)
        assertFalse(defCfg.showHiLoWind)
        assertFalse(defCfg.showTimeBadge)

        val sizes = listOf(
            Triple(155, 155, PixelWeatherRenderer.WidgetSizeMode.COMPACT),
            Triple(320, 155, PixelWeatherRenderer.WidgetSizeMode.MEDIUM),
            Triple(320, 250, PixelWeatherRenderer.WidgetSizeMode.LARGE)
        )
        for ((w, h, expectedMode) in sizes) {
            val m = PixelWeatherRenderer.computeWidgetLayout(
                w, h, 3.0f, showGround = true, showHourlyStrip = false, showTimeBadge = false
            )
            assertEquals(expectedMode, m.sizeMode)
            assertTrue(m.pxW <= 760 && m.pxH <= 760)
            assertFalse(m.showHourlyForecast)
            // Landscape gets > 72% of card height in minimal mode!
            val landShare = (m.sceneBottom - m.cardTop) / (m.cardBottom - m.cardTop)
            assertTrue("Expected lush landscape share > 0.72, got $landShare", landShare > 0.72f)
        }
    }
}
