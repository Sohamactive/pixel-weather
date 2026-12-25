package com.soham.pixelweather

import com.soham.pixelweather.data.PaletteTheme
import com.soham.pixelweather.data.WeatherForecast
import com.soham.pixelweather.data.WeatherRepository
import com.soham.pixelweather.data.WidgetConfig
import com.soham.pixelweather.data.withTheme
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
        assertEquals(24, fc.hourlyC.size) // fixture only includes 24 hourly samples
        assertEquals(75, fc.hourlyC[15].precipProb)
        assertEquals(3, fc.daily.size)
        assertEquals(WeatherCondition.FOG, fc.daily[0].condition)

        val revJson = """{ "city": "Ludhiana", "locality": "Ludhiana", "principalSubdivision": "Punjab" }"""
        assertEquals("Ludhiana", WeatherRepository.parseReverseGeocodeCity(revJson))
    }

    @Test
    fun v13PureArtDefaultsAndFullBleedLandscapeLayout() {
        val defCfg = WidgetConfig(appWidgetId = 7)
        assertFalse(defCfg.showBarStrip)
        assertFalse(defCfg.showHourlyStrip)
        assertTrue(defCfg.showCityCondition)
        assertTrue(defCfg.showTemperature)
        assertFalse(defCfg.showFeelsLike)
        assertFalse(defCfg.showHiLo)
        assertFalse(defCfg.showWind)
        assertFalse(defCfg.showHumidity)
        assertFalse(defCfg.showRainChance)
        assertFalse(defCfg.showAqi)
        assertFalse(defCfg.showLocalTime)
        assertTrue(defCfg.animatedWidget)
        assertEquals(15, defCfg.refreshMinutes)

        for ((w, h) in listOf(155 to 155, 320 to 155, 320 to 250)) {
            val m = PixelWeatherRenderer.computeWidgetLayout(
                w, h, 3.0f, showGround = true, showHourlyStrip = false, showTimeBadge = false, showBarStrip = false
            )
            // Pure pixel-art mode: landscape fills 100% of card height!
            assertEquals(m.cardBottom, m.sceneBottom, 0.01f)
            assertFalse(m.showBarStrip)
            assertFalse(m.showHourlyForecast)
        }
    }

    @Test
    fun animatedTwelveFramesDifferLoopAndStayUnderBinderByteBudget() {
        val hours = List(24) { PixelWeatherHour(temp = 19.0, condition = WeatherCondition.RAIN, intensity = 0.8) }
        val day = PixelWeatherEngine.createDay(hours, "06:30", "18:15")
        val pal = PixelWeatherEngine.paletteAt(day, 14.0)
        val renderer = PixelWeatherEngine.SceneRenderer()
        val hashes = mutableSetOf<Int>()
        assertEquals(12, PixelWeatherRenderer.ANIM_FRAME_COUNT)
        assertEquals(0.0, PixelWeatherRenderer.ANIM_FRAME_T[0], 0.0001)
        val step = PixelWeatherRenderer.ANIM_LOOP_PERIOD_SEC / PixelWeatherRenderer.ANIM_FRAME_COUNT
        assertEquals(
            PixelWeatherRenderer.ANIM_LOOP_PERIOD_SEC,
            PixelWeatherRenderer.ANIM_FRAME_T.last() + step,
            0.0001
        )
        for (i in 0 until PixelWeatherRenderer.ANIM_FRAME_COUNT) {
            renderer.render(
                day, pal,
                SceneState(
                    h = 14.0,
                    t = PixelWeatherRenderer.ANIM_FRAME_T[i],
                    rainT = PixelWeatherRenderer.ANIM_FRAME_RAIN_T[i]
                )
            )
            hashes.add(renderer.idx.contentHashCode())
        }
        assertEquals("All 12 animated frames should differ visually", 12, hashes.size)

        for ((w, h) in listOf(155 to 155, 320 to 155, 320 to 250, 390 to 155, 320 to 330)) {
            val m = PixelWeatherRenderer.computeWidgetLayout(
                w, h, 3.0f, showGround = true, forAnimation = true
            )
            val totalBytes = m.estimatedBytesRgb565 * PixelWeatherRenderer.ANIM_FRAME_COUNT
            assertTrue(
                "12-frame RGB_565 Binder budget exceeded for ${w}x${h}dp: $totalBytes bytes",
                totalBytes < PixelWeatherRenderer.BINDER_BUDGET_BYTES
            )
            assertTrue(m.pxW * m.pxH <= PixelWeatherRenderer.ANIM_MAX_PIXELS_PER_FRAME)
            assertEquals(m.cardBottom, m.sceneBottom, 0.01f)
        }
    }

    @Test
    fun airQualityJsonParsesAndFailsSoftly() {
        val json = """
            {
              "current": { "us_aqi": 42, "european_aqi": 18, "pm2_5": 11.4, "pm10": 19.0 }
            }
        """.trimIndent()
        val aq = WeatherRepository.parseAirQualityJson(json)
        assertNotNull(aq)
        assertEquals(42, aq!!.usAqi)
        assertEquals(11.4, aq.pm25!!, 0.01)
        assertEquals("Good", aq.category())
        assertNull(WeatherRepository.parseAirQualityJson("{not-json"))
        assertNull(WeatherRepository.parseAirQualityJson("""{"current":{}}"""))
    }

    @Test
    fun overnightCacheAdvancesIntoNextDayHours() {
        val hours = List(48) { h -> PixelWeatherHour(temp = 10.0 + (h % 24), condition = WeatherCondition.CLEAR) }
        val fc = WeatherForecast(
            cityId = "tokyo",
            cityName = "Tokyo",
            lat = 35.6,
            lon = 139.6,
            timezone = "Asia/Tokyo",
            currentHour = 22.0,
            currentTempC = 18.0,
            currentWindKmh = 8.0,
            sunrise = "06:30",
            sunset = "17:00",
            hourlyC = hours,
            daily = emptyList(),
            fetchedAtMillis = 1_000_000L
        )
        val later = fc.liveScene(useFahrenheit = false, nowMillis = 1_000_000L + 4 * 3_600_000L)
        assertEquals(1, later.dayIndex)
        assertEquals(2.0, later.hour, 0.01)
        assertEquals(24, later.hours.size)
        assertEquals(12.0, later.hours[2].temp, 0.01)
    }

    @Test
    fun retroPaletteThemesRemapFourInksWithoutChangingToneCurve() {
        val hours = List(24) { PixelWeatherHour(temp = 20.0, condition = WeatherCondition.CLEAR) }
        val day = PixelWeatherEngine.createDay(hours, "06:15", "18:45")
        val base = PixelWeatherEngine.paletteAt(day, 12.0)
        val gb = base.withTheme(PaletteTheme.GAME_BOY)
        assertEquals(0xFF0F380F.toInt(), gb.a[0])
        assertEquals(0xFF9BBC0F.toInt(), gb.mix[3])
        assertEquals(1.0, gb.wave, 0.0)
        assertSame(base.tone, gb.tone)
        val sky = base.withTheme(PaletteTheme.DYNAMIC_SKY)
        assertEquals(base.mix[1], sky.mix[1])
    }
}
