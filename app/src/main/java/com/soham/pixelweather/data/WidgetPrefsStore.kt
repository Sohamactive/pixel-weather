package com.soham.pixelweather.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class WidgetPrefsStore(context: Context) {
    private val prefs = context.getSharedPreferences("pixel_weather_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_CITIES = "saved_cities_v1"
        private const val KEY_GLOBAL = "global_settings_v1"
        private const val KEY_WIDGET_PREFIX = "widget_cfg_"
        private const val KEY_MIGRATED_V1_2 = "migrated_v1_2_minimal"

        val DEFAULT_CITIES = listOf(
            SavedCity(WidgetConfig.GPS_CITY_ID, "Current Location", "", "", 0.0, 0.0, isGps = true),
            SavedCity("bangalore", "Bengaluru", "Karnataka", "India", 12.9716, 77.5946),
            SavedCity("delhi", "New Delhi", "Delhi", "India", 28.6139, 77.2090),
            SavedCity("tokyo", "Tokyo", "Tokyo", "Japan", 35.6762, 139.6503)
        )
    }

    init {
        migrateExistingWidgetsToV12MinimalIfNeeded()
    }

    /**
     * One-time migration when upgrading from v1.0/v1.1 to v1.2:
     * switches already-placed widgets to the clean minimal look (no hourly strip, H/L line, or timestamp clutter).
     * Users can still re-enable any toggle in Widget Config afterwards.
     */
    private fun migrateExistingWidgetsToV12MinimalIfNeeded() {
        if (prefs.getBoolean(KEY_MIGRATED_V1_2, false)) return
        val editor = prefs.edit()
        for ((key, value) in prefs.all) {
            if (key.startsWith(KEY_WIDGET_PREFIX) && value is String) {
                try {
                    val o = JSONObject(value)
                    o.put("showHourlyStrip", false)
                    o.put("showHiLoWind", false)
                    o.put("showTimeBadge", false)
                    editor.putString(key, o.toString())
                } catch (_: Exception) {
                }
            }
        }
        editor.putBoolean(KEY_MIGRATED_V1_2, true).apply()
    }

    fun getCities(): List<SavedCity> {
        val raw = prefs.getString(KEY_CITIES, null) ?: return DEFAULT_CITIES
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<SavedCity>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(SavedCity(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    admin1 = o.optString("admin1", ""),
                    country = o.optString("country", ""),
                    lat = o.optDouble("lat", 0.0),
                    lon = o.optDouble("lon", 0.0),
                    isGps = o.optBoolean("isGps", false)
                ))
            }
            if (list.none { it.isGps }) list.add(0, DEFAULT_CITIES[0])
            list
        } catch (_: Exception) {
            DEFAULT_CITIES
        }
    }

    fun saveCities(cities: List<SavedCity>) {
        val arr = JSONArray()
        for (c in cities) {
            arr.put(JSONObject().apply {
                put("id", c.id)
                put("name", c.name)
                put("admin1", c.admin1)
                put("country", c.country)
                put("lat", c.lat)
                put("lon", c.lon)
                put("isGps", c.isGps)
            })
        }
        prefs.edit().putString(KEY_CITIES, arr.toString()).apply()
    }

    fun addOrUpdateCity(city: SavedCity): List<SavedCity> {
        val list = getCities().toMutableList()
        val idx = list.indexOfFirst { it.id == city.id }
        if (idx >= 0) list[idx] = city else list.add(city)
        saveCities(list)
        return list
    }

    fun removeCity(cityId: String): List<SavedCity> {
        if (cityId == WidgetConfig.GPS_CITY_ID) return getCities()
        val list = getCities().filter { it.id != cityId }
        saveCities(list)
        return list
    }

    fun getCity(cityId: String): SavedCity {
        val all = getCities()
        return all.firstOrNull { it.id == cityId } ?: all.firstOrNull { !it.isGps } ?: DEFAULT_CITIES[1]
    }

    fun getGlobalSettings(): GlobalSettings {
        val raw = prefs.getString(KEY_GLOBAL, null) ?: return GlobalSettings()
        return try {
            val o = JSONObject(raw)
            GlobalSettings(
                activeCityId = o.optString("activeCityId", "bangalore"),
                useFahrenheit = o.optBoolean("useFahrenheit", false),
                use24h = o.optBoolean("use24h", false),
                showGround = o.optBoolean("showGround", true)
            )
        } catch (_: Exception) {
            GlobalSettings()
        }
    }

    fun saveGlobalSettings(settings: GlobalSettings) {
        val o = JSONObject().apply {
            put("activeCityId", settings.activeCityId)
            put("useFahrenheit", settings.useFahrenheit)
            put("use24h", settings.use24h)
            put("showGround", settings.showGround)
        }
        prefs.edit().putString(KEY_GLOBAL, o.toString()).apply()
    }

    fun getWidgetConfig(appWidgetId: Int): WidgetConfig {
        val raw = prefs.getString(KEY_WIDGET_PREFIX + appWidgetId, null)
        if (raw == null) {
            val g = getGlobalSettings()
            return WidgetConfig(
                appWidgetId = appWidgetId,
                cityId = g.activeCityId,
                useFahrenheit = g.useFahrenheit,
                use24h = g.use24h,
                showGround = g.showGround,
                showHourlyStrip = false,
                showHiLoWind = false,
                showTimeBadge = false
            )
        }
        return try {
            val o = JSONObject(raw)
            WidgetConfig(
                appWidgetId = appWidgetId,
                cityId = o.optString("cityId", getGlobalSettings().activeCityId),
                useFahrenheit = o.optBoolean("useFahrenheit", false),
                use24h = o.optBoolean("use24h", false),
                showGround = o.optBoolean("showGround", true),
                showHourlyStrip = o.optBoolean("showHourlyStrip", false),
                showHiLoWind = o.optBoolean("showHiLoWind", false),
                showTimeBadge = o.optBoolean("showTimeBadge", false),
                cornerStyle = CornerStyle.fromKey(o.optString("cornerStyle")),
                pixelScale = PixelScale.fromKey(o.optString("pixelScale")),
                refreshMinutes = o.optInt("refreshMinutes", 30)
            )
        } catch (_: Exception) {
            WidgetConfig(appWidgetId = appWidgetId, cityId = getGlobalSettings().activeCityId)
        }
    }

    fun saveWidgetConfig(config: WidgetConfig) {
        val o = JSONObject().apply {
            put("cityId", config.cityId)
            put("useFahrenheit", config.useFahrenheit)
            put("use24h", config.use24h)
            put("showGround", config.showGround)
            put("showHourlyStrip", config.showHourlyStrip)
            put("showHiLoWind", config.showHiLoWind)
            put("showTimeBadge", config.showTimeBadge)
            put("cornerStyle", config.cornerStyle.key)
            put("pixelScale", config.pixelScale.key)
            put("refreshMinutes", config.refreshMinutes)
        }
        prefs.edit().putString(KEY_WIDGET_PREFIX + config.appWidgetId, o.toString()).apply()
    }

    fun deleteWidgetConfig(appWidgetId: Int) {
        prefs.edit().remove(KEY_WIDGET_PREFIX + appWidgetId).apply()
    }
}
