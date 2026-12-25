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
        private const val KEY_MIGRATED_V1_3 = "migrated_v1_3_pure_art_sync"
        private const val KEY_MIGRATED_V1_4 = "migrated_v1_4_floating_overlays"

        val DEFAULT_CITIES = listOf(
            SavedCity(WidgetConfig.GPS_CITY_ID, "Current Location", "", "", 0.0, 0.0, isGps = true),
            SavedCity("bangalore", "Bengaluru", "Karnataka", "India", 12.9716, 77.5946),
            SavedCity("delhi", "New Delhi", "Delhi", "India", 28.6139, 77.2090),
            SavedCity("tokyo", "Tokyo", "Tokyo", "Japan", 35.6762, 139.6503)
        )
    }

    init {
        migrateExistingWidgetsToV13IfNeeded()
        migrateExistingWidgetsToV14IfNeeded()
    }

    /**
     * One-time v1.3 migration: switches already-placed widgets to pure full-bleed animated pixel art
     * (no bottom bar graph, no clutter) and sets auto-refresh to 15 min if previously manual or >30m.
     */
    private fun migrateExistingWidgetsToV13IfNeeded() {
        if (prefs.getBoolean(KEY_MIGRATED_V1_3, false)) return
        val editor = prefs.edit()
        for ((key, value) in prefs.all) {
            if (key.startsWith(KEY_WIDGET_PREFIX) && value is String) {
                try {
                    val o = JSONObject(value)
                    o.put("showBarStrip", false)
                    o.put("showHourlyStrip", false)
                    o.put("showHiLoWind", false)
                    o.put("showTimeBadge", false)
                    o.put("animatedWidget", true)
                    val curRef = o.optInt("refreshMinutes", 15)
                    if (curRef == 0 || curRef > 30) o.put("refreshMinutes", 15)
                    editor.putString(key, o.toString())
                } catch (_: Exception) {
                }
            }
        }
        editor.putBoolean(KEY_MIGRATED_V1_3, true).apply()
    }

    /** Full-bleed landscape with floating overlays; drop the old opaque bottom bars. */
    private fun migrateExistingWidgetsToV14IfNeeded() {
        if (prefs.getBoolean(KEY_MIGRATED_V1_4, false)) return
        val editor = prefs.edit()
        for ((key, value) in prefs.all) {
            if (key.startsWith(KEY_WIDGET_PREFIX) && value is String) {
                try {
                    val o = JSONObject(value)
                    o.put("showBarStrip", false)
                    o.put("showHourlyStrip", false)
                    if (!o.has("showCityCondition")) o.put("showCityCondition", true)
                    if (!o.has("showTemperature")) o.put("showTemperature", true)
                    if (!o.has("showFeelsLike")) o.put("showFeelsLike", false)
                    if (!o.has("showHiLo")) o.put("showHiLo", o.optBoolean("showHiLoWind", false))
                    if (!o.has("showWind")) o.put("showWind", o.optBoolean("showHiLoWind", false))
                    if (!o.has("showHumidity")) o.put("showHumidity", false)
                    if (!o.has("showRainChance")) o.put("showRainChance", false)
                    if (!o.has("showAqi")) o.put("showAqi", false)
                    if (!o.has("showLocalTime")) o.put("showLocalTime", o.optBoolean("showTimeBadge", false))
                    editor.putString(key, o.toString())
                } catch (_: Exception) {
                }
            }
        }
        editor.putBoolean(KEY_MIGRATED_V1_4, true).apply()
    }

    fun getCities(): List<SavedCity> {
        val raw = prefs.getString(KEY_CITIES, null) ?: return DEFAULT_CITIES
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<SavedCity>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    SavedCity(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        admin1 = o.optString("admin1", ""),
                        country = o.optString("country", ""),
                        lat = o.optDouble("lat", 0.0),
                        lon = o.optDouble("lon", 0.0),
                        isGps = o.optBoolean("isGps", false)
                    )
                )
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
                showGround = o.optBoolean("showGround", true),
                paletteTheme = PaletteTheme.fromKey(o.optString("paletteTheme")),
                showCityCondition = o.optBoolean("showCityCondition", true),
                showTemperature = o.optBoolean("showTemperature", true),
                showFeelsLike = o.optBoolean("showFeelsLike", false),
                showHiLo = o.optBoolean("showHiLo", false),
                showWind = o.optBoolean("showWind", false),
                showHumidity = o.optBoolean("showHumidity", false),
                showRainChance = o.optBoolean("showRainChance", false),
                showAqi = o.optBoolean("showAqi", false),
                showLocalTime = o.optBoolean("showLocalTime", false)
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
            put("paletteTheme", settings.paletteTheme.key)
            put("showCityCondition", settings.showCityCondition)
            put("showTemperature", settings.showTemperature)
            put("showFeelsLike", settings.showFeelsLike)
            put("showHiLo", settings.showHiLo)
            put("showWind", settings.showWind)
            put("showHumidity", settings.showHumidity)
            put("showRainChance", settings.showRainChance)
            put("showAqi", settings.showAqi)
            put("showLocalTime", settings.showLocalTime)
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
                animatedWidget = true,
                showBarStrip = false,
                showHourlyStrip = false,
                showHiLoWind = false,
                showTimeBadge = false,
                showCityCondition = g.showCityCondition,
                showTemperature = g.showTemperature,
                showFeelsLike = g.showFeelsLike,
                showHiLo = g.showHiLo,
                showWind = g.showWind,
                showHumidity = g.showHumidity,
                showRainChance = g.showRainChance,
                showAqi = g.showAqi,
                showLocalTime = g.showLocalTime,
                refreshMinutes = 15,
                paletteTheme = g.paletteTheme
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
                animatedWidget = o.optBoolean("animatedWidget", true),
                showBarStrip = o.optBoolean("showBarStrip", false),
                showHourlyStrip = o.optBoolean("showHourlyStrip", false),
                showHiLoWind = o.optBoolean("showHiLoWind", false),
                showTimeBadge = o.optBoolean("showTimeBadge", false),
                showCityCondition = o.optBoolean("showCityCondition", true),
                showTemperature = o.optBoolean("showTemperature", true),
                showFeelsLike = o.optBoolean("showFeelsLike", false),
                showHiLo = o.optBoolean("showHiLo", o.optBoolean("showHiLoWind", false)),
                showWind = o.optBoolean("showWind", o.optBoolean("showHiLoWind", false)),
                showHumidity = o.optBoolean("showHumidity", false),
                showRainChance = o.optBoolean("showRainChance", false),
                showAqi = o.optBoolean("showAqi", false),
                showLocalTime = o.optBoolean("showLocalTime", o.optBoolean("showTimeBadge", false)),
                cornerStyle = CornerStyle.fromKey(o.optString("cornerStyle")),
                pixelScale = PixelScale.fromKey(o.optString("pixelScale")),
                refreshMinutes = o.optInt("refreshMinutes", 15),
                paletteTheme = PaletteTheme.fromKey(o.optString("paletteTheme", getGlobalSettings().paletteTheme.key))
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
            put("animatedWidget", config.animatedWidget)
            put("showBarStrip", config.showBarStrip)
            put("showHourlyStrip", config.showHourlyStrip)
            put("showHiLoWind", config.showHiLoWind)
            put("showTimeBadge", config.showTimeBadge)
            put("showCityCondition", config.showCityCondition)
            put("showTemperature", config.showTemperature)
            put("showFeelsLike", config.showFeelsLike)
            put("showHiLo", config.showHiLo)
            put("showWind", config.showWind)
            put("showHumidity", config.showHumidity)
            put("showRainChance", config.showRainChance)
            put("showAqi", config.showAqi)
            put("showLocalTime", config.showLocalTime)
            put("cornerStyle", config.cornerStyle.key)
            put("pixelScale", config.pixelScale.key)
            put("refreshMinutes", config.refreshMinutes)
            put("paletteTheme", config.paletteTheme.key)
        }
        prefs.edit().putString(KEY_WIDGET_PREFIX + config.appWidgetId, o.toString()).apply()
    }

    /** Applies global unit/clock/ground/theme updates to all placed widgets so home screen syncs immediately. */
    fun syncGlobalDisplayToAllWidgets(widgetIds: IntArray, global: GlobalSettings) {
        for (id in widgetIds) {
            val cur = getWidgetConfig(id)
            saveWidgetConfig(
                cur.copy(
                    useFahrenheit = global.useFahrenheit,
                    use24h = global.use24h,
                    showGround = global.showGround,
                    paletteTheme = global.paletteTheme,
                    showCityCondition = global.showCityCondition,
                    showTemperature = global.showTemperature,
                    showFeelsLike = global.showFeelsLike,
                    showHiLo = global.showHiLo,
                    showWind = global.showWind,
                    showHumidity = global.showHumidity,
                    showRainChance = global.showRainChance,
                    showAqi = global.showAqi,
                    showLocalTime = global.showLocalTime
                )
            )
        }
    }

    fun deleteWidgetConfig(appWidgetId: Int) {
        prefs.edit().remove(KEY_WIDGET_PREFIX + appWidgetId).apply()
    }
}
