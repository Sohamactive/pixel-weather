package com.soham.pixelweather.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.soham.pixelweather.engine.PixelWeatherEngine
import com.soham.pixelweather.engine.PixelWeatherHour
import com.soham.pixelweather.engine.WeatherCondition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Calendar
import java.util.Locale
import kotlin.coroutines.resume

class WeatherRepository(private val context: Context) {
    private val cachePrefs = context.getSharedPreferences("pixel_weather_cache", Context.MODE_PRIVATE)
    private val store = WidgetPrefsStore(context)

    companion object {
        private const val FORECAST_BASE = "https://api.open-meteo.com/v1/forecast"
        private const val AIR_QUALITY_BASE = "https://air-quality-api.open-meteo.com/v1/air-quality"
        private const val GEOCODE_BASE = "https://geocoding-api.open-meteo.com/v1/search"
        private const val REV_GEOCODE_BASE = "https://api.bigdatacloud.net/data/reverse-geocode-client"
        private const val USER_AGENT = "PixelWeatherAndroid/1.4"
        private const val HOURLY_PARSE_COUNT = 48

        /** Pure JVM-testable parser for Open-Meteo /v1/forecast response JSON (hourly + 7-day daily stats). */
        fun parseForecastJson(
            jsonStr: String,
            cityId: String,
            cityName: String,
            lat: Double,
            lon: Double,
            nowMillis: Long = System.currentTimeMillis(),
            airQuality: AirQuality? = null
        ): WeatherForecast {
            val root = JSONObject(jsonStr)
            val tz = root.optString("timezone", "auto")
            val current = root.optJSONObject("current")
            val hourly = root.getJSONObject("hourly")
            val dailyObj = root.optJSONObject("daily")

            val temps = hourly.getJSONArray("temperature_2m")
            val codes = hourly.getJSONArray("weather_code")
            val winds = hourly.optJSONArray("wind_speed_10m")
            val feels = hourly.optJSONArray("apparent_temperature")
            val hums = hourly.optJSONArray("relative_humidity_2m")
            val precs = hourly.optJSONArray("precipitation_probability")

            val count = minOf(HOURLY_PARSE_COUNT, temps.length(), codes.length())
            val hours = mutableListOf<PixelWeatherHour>()
            for (i in 0 until count) {
                val t = finiteOr(temps.optDouble(i, 20.0), 20.0)
                val code = codes.optInt(i, 0)
                val wind = finiteOr(winds?.optDouble(i, 0.0) ?: 0.0, 0.0)
                val fl = finiteOr(feels?.optDouble(i, t) ?: t, t)
                val hm = hums?.optInt(i, 0) ?: 0
                val pr = precs?.optInt(i, 0) ?: 0
                val (cond, intensity) = PixelWeatherEngine.fromWeatherCode(code)
                val finalCond = if (cond == WeatherCondition.CLEAR && wind >= 34.0) WeatherCondition.WIND else cond
                hours.add(
                    PixelWeatherHour(
                        temp = t,
                        condition = finalCond,
                        intensity = intensity,
                        windKmh = wind,
                        weatherCode = code,
                        feelsLike = fl,
                        humidity = hm,
                        precipProb = pr
                    )
                )
            }

            val dailyList = mutableListOf<DailyForecast>()
            if (dailyObj != null) {
                val dates = dailyObj.optJSONArray("time")
                val dCodes = dailyObj.optJSONArray("weather_code")
                val dMax = dailyObj.optJSONArray("temperature_2m_max")
                val dMin = dailyObj.optJSONArray("temperature_2m_min")
                val dSr = dailyObj.optJSONArray("sunrise")
                val dSs = dailyObj.optJSONArray("sunset")
                val dPrec = dailyObj.optJSONArray("precipitation_probability_max")
                val dUv = dailyObj.optJSONArray("uv_index_max")
                val dCount = minOf(7, dates?.length() ?: 0)
                for (i in 0 until dCount) {
                    val code = dCodes?.optInt(i, 0) ?: 0
                    val (cond, _) = PixelWeatherEngine.fromWeatherCode(code)
                    dailyList.add(
                        DailyForecast(
                            dateIso = dates?.optString(i, "") ?: "",
                            condition = cond,
                            weatherCode = code,
                            maxTempC = finiteOr(dMax?.optDouble(i, 25.0) ?: 25.0, 25.0),
                            minTempC = finiteOr(dMin?.optDouble(i, 15.0) ?: 15.0, 15.0),
                            precipProbMax = dPrec?.optInt(i, 0) ?: 0,
                            uvIndexMax = finiteOr(dUv?.optDouble(i, 0.0) ?: 0.0, 0.0),
                            sunrise = dSr?.optString(i, "06:15") ?: "06:15",
                            sunset = dSs?.optString(i, "18:30") ?: "18:30"
                        )
                    )
                }
            }

            val currentTimeStr = current?.optString("time", "") ?: ""
            val currentHour = parseIsoHour(currentTimeStr) ?: run {
                val cal = Calendar.getInstance()
                cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60.0
            }

            val hourIdx = currentHour.toInt().coerceIn(0, (hours.size - 1).coerceAtLeast(0))
            val currentTempC = finiteOr(
                current?.optDouble("temperature_2m", hours.getOrNull(hourIdx)?.temp ?: 20.0)
                    ?: hours.getOrNull(hourIdx)?.temp ?: 20.0,
                20.0
            )
            val currentWind = finiteOr(current?.optDouble("wind_speed_10m", 0.0) ?: 0.0, 0.0)

            val sunrise = dailyList.firstOrNull()?.sunrise
                ?: dailyObj?.optJSONArray("sunrise")?.optString(0, "06:15") ?: "06:15"
            val sunset = dailyList.firstOrNull()?.sunset
                ?: dailyObj?.optJSONArray("sunset")?.optString(0, "18:30") ?: "18:30"

            return WeatherForecast(
                cityId = cityId,
                cityName = cityName,
                lat = lat,
                lon = lon,
                timezone = tz,
                currentHour = currentHour.coerceIn(0.0, 23.95),
                currentTempC = currentTempC,
                currentWindKmh = currentWind,
                sunrise = sunrise,
                sunset = sunset,
                hourlyC = hours,
                daily = dailyList,
                fetchedAtMillis = nowMillis,
                airQuality = airQuality
            )
        }

        fun parseAirQualityJson(jsonStr: String): AirQuality? {
            return try {
                val root = JSONObject(jsonStr)
                val current = root.optJSONObject("current")
                val hourly = root.optJSONObject("hourly")
                val us = firstFiniteInt(current, "us_aqi") ?: firstHourlyInt(hourly, "us_aqi")
                val eu = firstFiniteInt(current, "european_aqi") ?: firstHourlyInt(hourly, "european_aqi")
                val pm25 = firstFiniteDouble(current, "pm2_5") ?: firstHourlyDouble(hourly, "pm2_5")
                val pm10 = firstFiniteDouble(current, "pm10") ?: firstHourlyDouble(hourly, "pm10")
                val aq = AirQuality(usAqi = us, europeanAqi = eu, pm25 = pm25, pm10 = pm10)
                if (aq.hasReadings) aq else null
            } catch (_: Exception) {
                null
            }
        }

        fun parseReverseGeocodeCity(jsonStr: String): String? {
            return try {
                val o = JSONObject(jsonStr)
                val city = o.optString("city", "").trim()
                if (city.isNotBlank()) return city
                val locality = o.optString("locality", "").trim()
                if (locality.isNotBlank()) return locality
                val principal = o.optString("principalSubdivision", "").trim()
                if (principal.isNotBlank()) return principal
                null
            } catch (_: Exception) {
                null
            }
        }

        fun parseIsoHour(iso: String): Double? {
            val m = Regex("T(\\d{1,2}):(\\d{2})").find(iso) ?: return null
            return m.groupValues[1].toDouble() + m.groupValues[2].toDouble() / 60.0
        }

        fun parseGeocodingJson(jsonStr: String): List<SavedCity> {
            val root = JSONObject(jsonStr)
            val arr = root.optJSONArray("results") ?: return emptyList()
            val out = mutableListOf<SavedCity>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val name = o.optString("name", "")
                if (name.isBlank()) continue
                val id = "city_${o.optLong("id", i.toLong())}"
                out.add(
                    SavedCity(
                        id = id,
                        name = name,
                        admin1 = o.optString("admin1", ""),
                        country = o.optString("country", ""),
                        lat = o.optDouble("latitude", 0.0),
                        lon = o.optDouble("longitude", 0.0),
                        isGps = false
                    )
                )
            }
            return out
        }

        fun fallbackForecast(city: SavedCity): WeatherForecast {
            val cal = Calendar.getInstance()
            val nowH = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60.0
            val sampleTemps = doubleArrayOf(
                17.0, 16.5, 16.0, 15.8, 15.5, 16.0,
                17.2, 19.0, 21.5, 23.8, 25.5, 27.0,
                28.2, 28.8, 28.5, 27.6, 26.2, 24.5,
                22.8, 21.2, 20.0, 19.0, 18.2, 17.5, 17.0
            )
            val hours = sampleTemps.mapIndexed { idx, t ->
                val cond = if (idx in 13..16) WeatherCondition.PARTLY_CLOUDY else WeatherCondition.CLEAR
                PixelWeatherHour(temp = t, condition = cond, intensity = 0.8, windKmh = 9.0, feelsLike = t + 0.5, humidity = 55, precipProb = 10)
            }
            return WeatherForecast(
                cityId = city.id,
                cityName = if (city.isGps) "Local" else city.name,
                lat = city.lat,
                lon = city.lon,
                timezone = "auto",
                currentHour = nowH,
                currentTempC = sampleTemps[cal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)],
                currentWindKmh = 9.0,
                sunrise = "06:30",
                sunset = "18:15",
                hourlyC = hours,
                daily = emptyList(),
                fetchedAtMillis = 0L
            )
        }

        private fun finiteOr(v: Double, fallback: Double): Double = if (v.isFinite()) v else fallback

        private fun firstFiniteInt(obj: JSONObject?, key: String): Int? {
            if (obj == null || !obj.has(key) || obj.isNull(key)) return null
            val v = obj.optDouble(key, Double.NaN)
            return if (v.isFinite()) v.toInt() else null
        }

        private fun firstFiniteDouble(obj: JSONObject?, key: String): Double? {
            if (obj == null || !obj.has(key) || obj.isNull(key)) return null
            val v = obj.optDouble(key, Double.NaN)
            return if (v.isFinite()) v else null
        }

        private fun firstHourlyInt(hourly: JSONObject?, key: String): Int? {
            val arr = hourly?.optJSONArray(key) ?: return null
            for (i in 0 until arr.length()) {
                val v = arr.optDouble(i, Double.NaN)
                if (v.isFinite()) return v.toInt()
            }
            return null
        }

        private fun firstHourlyDouble(hourly: JSONObject?, key: String): Double? {
            val arr = hourly?.optJSONArray(key) ?: return null
            for (i in 0 until arr.length()) {
                val v = arr.optDouble(i, Double.NaN)
                if (v.isFinite()) return v
            }
            return null
        }
    }

    fun getCachedForecast(cityId: String): WeatherForecast? {
        val raw = cachePrefs.getString("fc_$cityId", null) ?: return null
        return try {
            val o = JSONObject(raw)
            val hrs = o.getJSONArray("hourlyC")
            val list = mutableListOf<PixelWeatherHour>()
            for (i in 0 until hrs.length()) {
                val h = hrs.getJSONObject(i)
                val t = h.getDouble("temp")
                list.add(
                    PixelWeatherHour(
                        temp = t,
                        condition = WeatherCondition.fromKey(h.optString("condition")),
                        intensity = if (h.has("intensity")) h.getDouble("intensity") else null,
                        windKmh = h.optDouble("windKmh", 0.0),
                        weatherCode = h.optInt("weatherCode", 0),
                        feelsLike = h.optDouble("feelsLike", t),
                        humidity = h.optInt("humidity", 0),
                        precipProb = h.optInt("precipProb", 0)
                    )
                )
            }
            val dailyList = mutableListOf<DailyForecast>()
            val dArr = o.optJSONArray("daily")
            if (dArr != null) {
                for (i in 0 until dArr.length()) {
                    val d = dArr.getJSONObject(i)
                    dailyList.add(
                        DailyForecast(
                            dateIso = d.optString("dateIso", ""),
                            condition = WeatherCondition.fromKey(d.optString("condition")),
                            weatherCode = d.optInt("weatherCode", 0),
                            maxTempC = d.optDouble("maxTempC", 25.0),
                            minTempC = d.optDouble("minTempC", 15.0),
                            precipProbMax = d.optInt("precipProbMax", 0),
                            uvIndexMax = d.optDouble("uvIndexMax", 0.0),
                            sunrise = d.optString("sunrise", "06:15"),
                            sunset = d.optString("sunset", "18:30")
                        )
                    )
                }
            }
            val aqObj = o.optJSONObject("airQuality")
            val aq = if (aqObj != null) {
                AirQuality(
                    usAqi = if (aqObj.has("usAqi") && !aqObj.isNull("usAqi")) aqObj.optInt("usAqi") else null,
                    europeanAqi = if (aqObj.has("europeanAqi") && !aqObj.isNull("europeanAqi")) aqObj.optInt("europeanAqi") else null,
                    pm25 = if (aqObj.has("pm25") && !aqObj.isNull("pm25")) aqObj.optDouble("pm25") else null,
                    pm10 = if (aqObj.has("pm10") && !aqObj.isNull("pm10")) aqObj.optDouble("pm10") else null
                ).takeIf { it.hasReadings }
            } else null
            WeatherForecast(
                cityId = o.getString("cityId"),
                cityName = o.getString("cityName"),
                lat = o.getDouble("lat"),
                lon = o.getDouble("lon"),
                timezone = o.optString("timezone", "auto"),
                currentHour = o.optDouble("currentHour", 12.0),
                currentTempC = o.optDouble("currentTempC", 20.0),
                currentWindKmh = o.optDouble("currentWindKmh", 0.0),
                sunrise = o.optString("sunrise", "06:15"),
                sunset = o.optString("sunset", "18:30"),
                hourlyC = list,
                daily = dailyList,
                fetchedAtMillis = o.optLong("fetchedAtMillis", 0L),
                airQuality = aq
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun saveCachedForecast(fc: WeatherForecast) {
        val hrs = JSONArray()
        for (h in fc.hourlyC) {
            hrs.put(JSONObject().apply {
                put("temp", h.temp)
                put("condition", h.condition.key)
                if (h.intensity != null) put("intensity", h.intensity)
                put("windKmh", h.windKmh)
                put("weatherCode", h.weatherCode)
                put("feelsLike", h.feelsLike)
                put("humidity", h.humidity)
                put("precipProb", h.precipProb)
            })
        }
        val dArr = JSONArray()
        for (d in fc.daily) {
            dArr.put(JSONObject().apply {
                put("dateIso", d.dateIso)
                put("condition", d.condition.key)
                put("weatherCode", d.weatherCode)
                put("maxTempC", d.maxTempC)
                put("minTempC", d.minTempC)
                put("precipProbMax", d.precipProbMax)
                put("uvIndexMax", d.uvIndexMax)
                put("sunrise", d.sunrise)
                put("sunset", d.sunset)
            })
        }
        val o = JSONObject().apply {
            put("cityId", fc.cityId)
            put("cityName", fc.cityName)
            put("lat", fc.lat)
            put("lon", fc.lon)
            put("timezone", fc.timezone)
            put("currentHour", fc.currentHour)
            put("currentTempC", fc.currentTempC)
            put("currentWindKmh", fc.currentWindKmh)
            put("sunrise", fc.sunrise)
            put("sunset", fc.sunset)
            put("hourlyC", hrs)
            put("daily", dArr)
            put("fetchedAtMillis", fc.fetchedAtMillis)
            fc.airQuality?.let { aq ->
                put("airQuality", JSONObject().apply {
                    aq.usAqi?.let { put("usAqi", it) }
                    aq.europeanAqi?.let { put("europeanAqi", it) }
                    aq.pm25?.let { put("pm25", it) }
                    aq.pm10?.let { put("pm10", it) }
                })
            }
        }
        cachePrefs.edit().putString("fc_${fc.cityId}", o.toString()).apply()
    }

    fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun resolveLastKnownLocation(): Location? {
        if (!hasLocationPermission()) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = listOf(
            LocationManager.NETWORK_PROVIDER,
            LocationManager.GPS_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        )
        var best: Location? = null
        for (p in providers) {
            try {
                if (!lm.isProviderEnabled(p) && p != LocationManager.PASSIVE_PROVIDER) continue
                val loc = lm.getLastKnownLocation(p) ?: continue
                if (best == null || loc.time > best.time) best = loc
            } catch (_: SecurityException) {
            } catch (_: Exception) {
            }
        }
        return best
    }

    private fun saveLastGps(lat: Double, lon: Double, name: String) {
        cachePrefs.edit()
            .putString("gps_lat", lat.toString())
            .putString("gps_lon", lon.toString())
            .putString("gps_name", name)
            .apply()
    }

    private fun lastGpsOrNull(): Triple<Double, Double, String>? {
        val lat = cachePrefs.getString("gps_lat", null)?.toDoubleOrNull() ?: return null
        val lon = cachePrefs.getString("gps_lon", null)?.toDoubleOrNull() ?: return null
        val name = cachePrefs.getString("gps_name", null)?.takeIf { it.isNotBlank() } ?: "Local"
        return Triple(lat, lon, name)
    }

    /** Resolves GPS coordinates to a real city name via cache -> Android Geocoder -> BigDataCloud fallback. */
    private suspend fun resolveCityName(lat: Double, lon: Double): String {
        val coordKey = String.format(Locale.US, "rev_%.2f_%.2f", lat, lon)
        cachePrefs.getString(coordKey, null)?.takeIf { it.isNotBlank() }?.let { return it }

        val fromAndroid = withTimeoutOrNull(4_000L) { geocodeWithAndroid(lat, lon) }
        if (!fromAndroid.isNullOrBlank()) {
            cachePrefs.edit().putString(coordKey, fromAndroid).apply()
            return fromAndroid
        }

        try {
            val url = String.format(
                Locale.US,
                "%s?latitude=%.4f&longitude=%.4f&localityLanguage=en",
                REV_GEOCODE_BASE, lat, lon
            )
            val found = parseReverseGeocodeCity(httpGet(url))
            if (!found.isNullOrBlank()) {
                cachePrefs.edit().putString(coordKey, found).apply()
                return found
            }
        } catch (_: Exception) {
        }

        return "Local"
    }

    private suspend fun geocodeWithAndroid(lat: Double, lon: Double): String? {
        if (!Geocoder.isPresent()) return null
        return try {
            if (Build.VERSION.SDK_INT >= 33) {
                withTimeoutOrNull(3_500L) {
                    suspendCancellableCoroutine { cont ->
                        val geocoder = Geocoder(context, Locale.getDefault())
                        geocoder.getFromLocation(lat, lon, 1) { list ->
                            val addr = list.firstOrNull()
                            val found = listOfNotNull(addr?.locality, addr?.subAdminArea, addr?.adminArea)
                                .firstOrNull { it.isNotBlank() }
                            if (cont.isActive) cont.resume(found)
                        }
                    }
                }
            } else {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    @Suppress("DEPRECATION")
                    val list = Geocoder(context, Locale.getDefault()).getFromLocation(lat, lon, 1)
                    val addr = list?.firstOrNull()
                    listOfNotNull(addr?.locality, addr?.subAdminArea, addr?.adminArea)
                        .firstOrNull { it.isNotBlank() }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchAirQualityOrNull(lat: Double, lon: Double): AirQuality? {
        return try {
            val url = String.format(
                Locale.US,
                "%s?latitude=%.4f&longitude=%.4f&current=us_aqi,european_aqi,pm2_5,pm10&timezone=auto",
                AIR_QUALITY_BASE, lat, lon
            )
            parseAirQualityJson(httpGet(url))
        } catch (_: Exception) {
            null
        }
    }

    suspend fun fetchForecastForCity(cityId: String, forceRefresh: Boolean = true): WeatherForecast =
        withContext(Dispatchers.IO) {
            val city = store.getCity(cityId)
            val cached = getCachedForecast(city.id)
            if (!forceRefresh && cached != null && cached.daily.isNotEmpty() &&
                (System.currentTimeMillis() - cached.fetchedAtMillis) < 10 * 60 * 1000L
            ) {
                return@withContext cached
            }

            var lat = city.lat
            var lon = city.lon
            var name = city.name

            if (city.isGps) {
                val loc = resolveLastKnownLocation()
                if (loc != null) {
                    lat = loc.latitude
                    lon = loc.longitude
                    name = resolveCityName(lat, lon)
                    saveLastGps(lat, lon, name)
                } else {
                    val last = lastGpsOrNull()
                    if (cached != null) {
                        return@withContext cached
                    } else if (last != null) {
                        lat = last.first
                        lon = last.second
                        name = last.third
                    } else {
                        return@withContext fallbackForecast(city).copy(
                            cityName = if (hasLocationPermission()) "Waiting for GPS" else "Location permission needed"
                        )
                    }
                }
            }

            val urlStr = String.format(
                Locale.US,
                "%s?latitude=%.4f&longitude=%.4f&current=temperature_2m,weather_code,wind_speed_10m&hourly=temperature_2m,apparent_temperature,relative_humidity_2m,wind_speed_10m,precipitation_probability,weather_code&daily=weather_code,temperature_2m_max,temperature_2m_min,sunrise,sunset,precipitation_probability_max,uv_index_max&timezone=auto&forecast_days=7",
                FORECAST_BASE, lat, lon
            )

            try {
                val body = httpGet(urlStr)
                val aq = fetchAirQualityOrNull(lat, lon) ?: cached?.airQuality
                val fc = parseForecastJson(body, city.id, name, lat, lon, airQuality = aq)
                saveCachedForecast(fc)
                fc
            } catch (_: Exception) {
                cached ?: fallbackForecast(city)
            }
        }

    suspend fun searchCities(query: String): List<SavedCity> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.length < 2) return@withContext emptyList()
        val encoded = URLEncoder.encode(q, "UTF-8")
        val urlStr = "$GEOCODE_BASE?name=$encoded&count=10&language=en&format=json"
        try {
            parseGeocodingJson(httpGet(urlStr))
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun httpGet(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 12_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            body
        } finally {
            conn.disconnect()
        }
    }
}
