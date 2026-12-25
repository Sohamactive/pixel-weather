package com.soham.pixelweather.ui

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.soham.pixelweather.R
import com.soham.pixelweather.data.*
import com.soham.pixelweather.engine.PixelWeatherEngine
import com.soham.pixelweather.engine.PixelWeatherRenderer
import com.soham.pixelweather.engine.WeatherCondition
import com.soham.pixelweather.widget.PixelWeatherWidgetProvider
import com.soham.pixelweather.widget.WeatherUpdateWorker
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.floor
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_CITY_ID = "extra_city_id"
        private const val REQ_LOCATION = 401
    }

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var studioPreviewJob: Job? = null
    private var forecastJob: Job? = null
    private var forecastGeneration = 0
    private lateinit var store: WidgetPrefsStore
    private lateinit var repo: WeatherRepository

    private lateinit var pixelView: PixelWeatherView
    private lateinit var tvStatus: TextView
    private lateinit var citiesBar: LinearLayout
    private lateinit var tvScrubInfo: TextView
    private lateinit var seekHour: SeekBar
    private lateinit var tvDayMeta: TextView
    private lateinit var tvStatsHeading: TextView
    private lateinit var statsGrid: LinearLayout
    private lateinit var hourlyStripContainer: LinearLayout
    private lateinit var dailyForecastContainer: LinearLayout
    private lateinit var ivWidgetPreview: ImageView
    private lateinit var btnPreview2x2: TextView
    private lateinit var btnPreview4x2: TextView
    private lateinit var btnPreview4x3: TextView
    private lateinit var btnToggleUnit: TextView
    private lateinit var btnToggleClock: TextView
    private lateinit var btnToggleGround: TextView
    private lateinit var btnToggleTheme: TextView
    private lateinit var activeWidgetsContainer: LinearLayout
    private lateinit var cbShowCity: CheckBox
    private lateinit var cbShowTemp: CheckBox
    private lateinit var cbShowFeels: CheckBox
    private lateinit var cbShowHiLo: CheckBox
    private lateinit var cbShowWind: CheckBox
    private lateinit var cbShowHumidity: CheckBox
    private lateinit var cbShowRain: CheckBox
    private lateinit var cbShowAqi: CheckBox
    private lateinit var cbShowTime: CheckBox

    private var global = GlobalSettings()
    private var currentForecast: WeatherForecast? = null
    private var currentDay: PixelWeatherEngine.PixelWeatherDay? = null
    private var scrubbedHour = 12.0
    private var previewSizePreset = 1
    private var updatingSeekProgrammatically = false
    private var bindingOverlays = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = WidgetPrefsStore(this)
        repo = WeatherRepository(this)
        global = store.getGlobalSettings()

        intent?.getStringExtra(EXTRA_CITY_ID)?.let { cid ->
            global = global.copy(activeCityId = cid)
            store.saveGlobalSettings(global)
        }

        bindViews()
        setupListeners()
        rebuildCitiesBar()
        updateGlobalToggleLabels()
        bindOverlayChecks()
        WeatherUpdateWorker.ensureScheduledForAll(this)
        loadCityForecast(global.activeCityId, forceRefresh = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_CITY_ID)?.let { cid ->
            global = global.copy(activeCityId = cid)
            store.saveGlobalSettings(global)
            rebuildCitiesBar()
            loadCityForecast(cid, forceRefresh = false)
        }
    }

    override fun onResume() {
        super.onResume()
        pixelView.resumeAnimation()
        refreshActiveWidgetsList()
    }

    override fun onPause() {
        pixelView.pauseAnimation()
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun bindViews() {
        pixelView = findViewById(R.id.pixel_weather_view)
        tvStatus = findViewById(R.id.tv_status)
        citiesBar = findViewById(R.id.cities_bar)
        tvScrubInfo = findViewById(R.id.tv_scrub_info)
        seekHour = findViewById(R.id.seek_hour)
        tvDayMeta = findViewById(R.id.tv_day_meta)
        tvStatsHeading = findViewById(R.id.tv_stats_heading)
        statsGrid = findViewById(R.id.stats_grid)
        hourlyStripContainer = findViewById(R.id.hourly_strip_container)
        dailyForecastContainer = findViewById(R.id.daily_forecast_container)
        ivWidgetPreview = findViewById(R.id.iv_widget_preview)
        btnPreview2x2 = findViewById(R.id.btn_preview_2x2)
        btnPreview4x2 = findViewById(R.id.btn_preview_4x2)
        btnPreview4x3 = findViewById(R.id.btn_preview_4x3)
        btnToggleUnit = findViewById(R.id.btn_toggle_unit)
        btnToggleClock = findViewById(R.id.btn_toggle_clock)
        btnToggleGround = findViewById(R.id.btn_toggle_ground)
        btnToggleTheme = findViewById(R.id.btn_toggle_theme)
        activeWidgetsContainer = findViewById(R.id.active_widgets_container)
        cbShowCity = findViewById(R.id.cb_show_city)
        cbShowTemp = findViewById(R.id.cb_show_temp)
        cbShowFeels = findViewById(R.id.cb_show_feels)
        cbShowHiLo = findViewById(R.id.cb_show_hilo)
        cbShowWind = findViewById(R.id.cb_show_wind)
        cbShowHumidity = findViewById(R.id.cb_show_humidity)
        cbShowRain = findViewById(R.id.cb_show_rain)
        cbShowAqi = findViewById(R.id.cb_show_aqi)
        cbShowTime = findViewById(R.id.cb_show_time)
        PixelUi.applyTree(findViewById(android.R.id.content))
        tvScrubInfo.typeface = Typeface.MONOSPACE
        tvDayMeta.typeface = Typeface.MONOSPACE
    }

    private fun setupListeners() {
        findViewById<TextView>(R.id.btn_refresh).setOnClickListener {
            loadCityForecast(global.activeCityId, forceRefresh = true)
        }

        findViewById<TextView>(R.id.btn_now).setOnClickListener {
            val fc = currentForecast ?: return@setOnClickListener
            setScrubbedHour(fc.liveScene(global.useFahrenheit).hour, updateView = true)
        }

        pixelView.onHourScrubbed = { h ->
            setScrubbedHour(h, updateView = false)
        }

        seekHour.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && !updatingSeekProgrammatically) {
                    setScrubbedHour(progress / 10.0, updateView = true)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                renderStudioPreviewAsync()
            }
        })

        btnPreview2x2.setOnClickListener { selectPreviewPreset(0) }
        btnPreview4x2.setOnClickListener { selectPreviewPreset(1) }
        btnPreview4x3.setOnClickListener { selectPreviewPreset(2) }

        btnToggleUnit.setOnClickListener {
            global = global.copy(useFahrenheit = !global.useFahrenheit)
            onGlobalDisplaySettingChanged()
        }
        btnToggleClock.setOnClickListener {
            global = global.copy(use24h = !global.use24h)
            onGlobalDisplaySettingChanged()
        }
        btnToggleGround.setOnClickListener {
            global = global.copy(showGround = !global.showGround)
            onGlobalDisplaySettingChanged()
        }
        btnToggleTheme.setOnClickListener {
            val themes = PaletteTheme.entries
            val next = themes[(themes.indexOf(global.paletteTheme) + 1) % themes.size]
            global = global.copy(paletteTheme = next)
            onGlobalDisplaySettingChanged()
        }

        val overlayListener = CompoundButton.OnCheckedChangeListener { _, _ ->
            if (bindingOverlays) return@OnCheckedChangeListener
            global = global.copy(
                showCityCondition = cbShowCity.isChecked,
                showTemperature = cbShowTemp.isChecked,
                showFeelsLike = cbShowFeels.isChecked,
                showHiLo = cbShowHiLo.isChecked,
                showWind = cbShowWind.isChecked,
                showHumidity = cbShowHumidity.isChecked,
                showRainChance = cbShowRain.isChecked,
                showAqi = cbShowAqi.isChecked,
                showLocalTime = cbShowTime.isChecked
            )
            onGlobalDisplaySettingChanged()
        }
        listOf(
            cbShowCity, cbShowTemp, cbShowFeels, cbShowHiLo, cbShowWind,
            cbShowHumidity, cbShowRain, cbShowAqi, cbShowTime
        ).forEach { it.setOnCheckedChangeListener(overlayListener) }

        findViewById<TextView>(R.id.btn_pin_widget).setOnClickListener {
            requestPinHomeScreenWidget()
        }
    }

    private fun onGlobalDisplaySettingChanged() {
        store.saveGlobalSettings(global)
        updateGlobalToggleLabels()
        applyForecastToUi()
        scope.launch(Dispatchers.IO) {
            val mgr = AppWidgetManager.getInstance(this@MainActivity)
            val ids = mgr.getAppWidgetIds(ComponentName(this@MainActivity, PixelWeatherWidgetProvider::class.java))
            store.syncGlobalDisplayToAllWidgets(ids, global)
            PixelWeatherWidgetProvider.updateAllWidgetsFromCache(this@MainActivity)
        }
    }

    private fun syncWidgetsFromCacheAsync() {
        scope.launch(Dispatchers.IO) {
            PixelWeatherWidgetProvider.updateAllWidgetsFromCache(this@MainActivity)
        }
    }

    private fun selectPreviewPreset(preset: Int) {
        previewSizePreset = preset
        val buttons = listOf(btnPreview2x2, btnPreview4x2, btnPreview4x3)
        buttons.forEachIndexed { idx, tv ->
            val sel = idx == preset
            tv.setBackgroundResource(if (sel) R.drawable.bg_chip_selected else R.drawable.bg_chip)
            tv.setTextColor(ContextCompat.getColor(this, if (sel) R.color.accent_ink else R.color.text_primary))
        }
        renderStudioPreviewAsync()
    }

    private fun updateGlobalToggleLabels() {
        btnToggleUnit.text = if (global.useFahrenheit) "Unit: °F" else "Unit: °C"
        btnToggleClock.text = if (global.use24h) "Clock: 24h" else "Clock: 12h"
        btnToggleGround.text = if (global.showGround) "Ground: On" else "Ground: Off"
        btnToggleTheme.text = "Theme: ${global.paletteTheme.label}"
    }

    private fun bindOverlayChecks() {
        bindingOverlays = true
        cbShowCity.isChecked = global.showCityCondition
        cbShowTemp.isChecked = global.showTemperature
        cbShowFeels.isChecked = global.showFeelsLike
        cbShowHiLo.isChecked = global.showHiLo
        cbShowWind.isChecked = global.showWind
        cbShowHumidity.isChecked = global.showHumidity
        cbShowRain.isChecked = global.showRainChance
        cbShowAqi.isChecked = global.showAqi
        cbShowTime.isChecked = global.showLocalTime
        bindingOverlays = false
    }

    private fun rebuildCitiesBar() {
        citiesBar.removeAllViews()
        val density = resources.displayMetrics.density
        val cities = store.getCities()

        for (c in cities) {
            val selected = c.id == global.activeCityId
            val chip = TextView(this).apply {
                text = if (c.isGps) "◎ GPS" else c.name
                textSize = 12.5f
                PixelUi.apply(this, bold = true)
                gravity = Gravity.CENTER
                setPadding((14 * density).roundToInt(), (7 * density).roundToInt(), (14 * density).roundToInt(), (7 * density).roundToInt())
                setBackgroundResource(if (selected) R.drawable.bg_chip_selected else R.drawable.bg_chip)
                setTextColor(ContextCompat.getColor(this@MainActivity, if (selected) R.color.accent_ink else R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (8 * density).roundToInt() }

                setOnClickListener {
                    if (c.isGps) ensureLocationPermissionIfNeeded()
                    global = global.copy(activeCityId = c.id)
                    store.saveGlobalSettings(global)
                    rebuildCitiesBar()
                    loadCityForecast(c.id, forceRefresh = true)
                }
                if (!c.isGps) {
                    setOnLongClickListener {
                        PixelUi.showConfirm(
                            this@MainActivity,
                            "REMOVE CITY",
                            "Remove ${c.name} from saved cities?"
                        ) {
                            val remaining = store.removeCity(c.id)
                            if (global.activeCityId == c.id) {
                                global = global.copy(activeCityId = remaining.first().id)
                                store.saveGlobalSettings(global)
                                loadCityForecast(global.activeCityId, forceRefresh = false)
                            }
                            rebuildCitiesBar()
                        }
                        true
                    }
                }
            }
            citiesBar.addView(chip)
        }

        val addChip = TextView(this).apply {
            text = getString(R.string.add_city)
            textSize = 12.5f
            PixelUi.apply(this, bold = true)
            gravity = Gravity.CENTER
            setPadding((14 * density).roundToInt(), (7 * density).roundToInt(), (14 * density).roundToInt(), (7 * density).roundToInt())
            setBackgroundResource(R.drawable.bg_chip)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_gold))
            setOnClickListener { showAddCityDialog() }
        }
        citiesBar.addView(addChip)
    }

    private fun ensureLocationPermissionIfNeeded() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOCATION) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                if (global.activeCityId == WidgetConfig.GPS_CITY_ID) {
                    loadCityForecast(WidgetConfig.GPS_CITY_ID, forceRefresh = true)
                }
            } else {
                tvStatus.text = "Location permission denied · GPS widgets need coarse location"
            }
        }
    }

    private fun loadCityForecast(cityId: String, forceRefresh: Boolean) {
        val city = store.getCity(cityId)
        val cached = repo.getCachedForecast(city.id) ?: WeatherRepository.fallbackForecast(city)
        currentForecast = cached
        scrubbedHour = cached.liveScene(global.useFahrenheit).hour
        applyForecastToUi(snapHour = scrubbedHour)
        tvStatus.text = if (forceRefresh) "Syncing ${city.name}…" else "Cached · ${city.name}"

        val generation = ++forecastGeneration
        forecastJob?.cancel()
        forecastJob = scope.launch {
            val fresh = repo.fetchForecastForCity(city.id, forceRefresh = forceRefresh)
            if (generation != forecastGeneration || global.activeCityId != city.id) return@launch
            currentForecast = fresh
            scrubbedHour = fresh.liveScene(global.useFahrenheit).hour
            applyForecastToUi(snapHour = scrubbedHour)
            tvStatus.text = when {
                fresh.fetchedAtMillis <= 0L -> "Offline · ${fresh.cityName}"
                fresh.isStale() -> "Cached · ${fresh.cityName} (stale)"
                fresh.airQuality == null -> "Auto-Sync · ${fresh.cityName} (AQI unavailable)"
                else -> "Auto-Sync · ${fresh.cityName} (Open-Meteo)"
            }
            syncWidgetsFromCacheAsync()
        }
    }

    private fun applyForecastToUi(snapHour: Double? = null) {
        val fc = currentForecast ?: return
        val live = fc.liveScene(global.useFahrenheit)
        currentDay = PixelWeatherEngine.createDay(
            live.hours,
            live.sunrise,
            live.sunset,
            global.useFahrenheit
        )
        pixelView.setWeatherData(
            fc = fc,
            fahrenheit = global.useFahrenheit,
            clock24h = global.use24h,
            ground = global.showGround,
            theme = global.paletteTheme,
            snapHour = snapHour
        )
        setScrubbedHour(snapHour ?: scrubbedHour, updateView = false)

        val u = if (global.useFahrenheit) "°F" else "°C"
        val hi = fc.highTemp(global.useFahrenheit).roundToInt()
        val lo = fc.lowTemp(global.useFahrenheit).roundToInt()
        val wind = fc.currentWindKmh.roundToInt()
        val liveDaily = fc.liveDaily()
        val sr = (liveDaily?.sunrise ?: fc.sunrise).substringAfter("T", liveDaily?.sunrise ?: fc.sunrise).take(5)
        val ss = (liveDaily?.sunset ?: fc.sunset).substringAfter("T", liveDaily?.sunset ?: fc.sunset).take(5)
        tvDayMeta.text = "H: $hi$u  L: $lo$u  ·  Wind: $wind km/h  ·  ☀ $sr / ☾ $ss"

        renderHourlyAndDailyStats(fc)
        renderStudioPreviewAsync()
    }

    private fun setScrubbedHour(h: Double, updateView: Boolean) {
        val fc = currentForecast ?: return
        val day = currentDay ?: return
        scrubbedHour = h.coerceIn(0.0, 23.9)
        if (updateView) pixelView.setTargetHour(scrubbedHour)

        updatingSeekProgrammatically = true
        seekHour.progress = (scrubbedHour * 10.0).roundToInt().coerceIn(0, 230)
        updatingSeekProgrammatically = false

        val cond = PixelWeatherEngine.conditionLabel(day, scrubbedHour, global.use24h)
        val temp = day.temp(scrubbedHour).roundToInt()
        val unitStr = if (global.useFahrenheit) "°F" else "°C"
        val timeStr = PixelWeatherEngine.timeLabel(scrubbedHour, global.use24h)
        tvScrubInfo.text = "$timeStr  •  $cond  •  $temp$unitStr"

        renderSelectedHourStatsGrid(fc, day)
    }

    private fun pixelLabel(text: String, size: Float, color: Int, bold: Boolean = false, mono: Boolean = false): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = size
            PixelUi.apply(this, bold = bold, mono = mono)
            setTextColor(ContextCompat.getColor(this@MainActivity, color))
        }
    }

    private fun renderSelectedHourStatsGrid(fc: WeatherForecast, day: PixelWeatherEngine.PixelWeatherDay) {
        statsGrid.removeAllViews()
        val density = resources.displayMetrics.density
        val idx = scrubbedHour.roundToInt().coerceIn(0, day.last)
        val hr = day.hours[idx]
        val u = if (global.useFahrenheit) "°F" else "°C"

        tvStatsHeading.text = "WEATHER STATS · ${fc.cityName.uppercase(Locale.US)} (${PixelWeatherEngine.timeLabel(scrubbedHour, global.use24h)})"

        val hi = fc.highTemp(global.useFahrenheit).roundToInt()
        val lo = fc.lowTemp(global.useFahrenheit).roundToInt()
        val liveDaily = fc.liveDaily()
        val sr = (liveDaily?.sunrise ?: fc.sunrise).substringAfter("T", liveDaily?.sunrise ?: fc.sunrise).take(5)
        val ss = (liveDaily?.sunset ?: fc.sunset).substringAfter("T", liveDaily?.sunset ?: fc.sunset).take(5)
        val uv = liveDaily?.uvIndexMax?.let { String.format(Locale.US, "%.1f", it) } ?: "--"
        val aq = fc.airQuality
        val aqiText = if (aq != null) "${aq.aqiLabel()} · ${aq.category()}" else "--"
        val pmText = aq?.pm25Label() ?: "--"

        val cards = listOf(
            "FEELS LIKE" to "${hr.feelsLike.roundToInt()}$u",
            "HIGH / LOW" to "$hi° / $lo°",
            "HUMIDITY" to "${hr.humidity}%",
            "WIND" to "${hr.windKmh.roundToInt()} km/h",
            "RAIN CHANCE" to "${hr.precipProb}%",
            "SUN · UV" to "$sr–$ss · UV $uv",
            "AIR QUALITY" to aqiText,
            "PM2.5" to pmText
        )

        for (rowIdx in 0 until 4) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * density).roundToInt() }
            }
            for (colIdx in 0 until 2) {
                val (label, value) = cards[rowIdx * 2 + colIdx]
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_chip)
                    setPadding((12 * density).roundToInt(), (9 * density).roundToInt(), (12 * density).roundToInt(), (9 * density).roundToInt())
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (colIdx == 0) marginEnd = (8 * density).roundToInt()
                    }
                }
                cell.addView(pixelLabel(label, 10f, R.color.text_secondary, mono = true))
                cell.addView(pixelLabel(value, 14f, R.color.text_primary, bold = true, mono = true).apply {
                    setPadding(0, (3 * density).roundToInt(), 0, 0)
                })
                row.addView(cell)
            }
            statsGrid.addView(row)
        }
    }

    private fun renderHourlyAndDailyStats(fc: WeatherForecast) {
        val density = resources.displayMetrics.density
        val live = fc.liveScene(global.useFahrenheit)
        val hourly = live.hours
        val day = currentDay ?: PixelWeatherEngine.createDay(hourly, live.sunrise, live.sunset, global.useFahrenheit)

        hourlyStripContainer.removeAllViews()
        val startH = floor(live.hour).toInt().coerceIn(0, maxOf(0, hourly.size - 1))
        for (offset in 0 until minOf(18, hourly.size - startH)) {
            val hIdx = startH + offset
            val item = hourly[hIdx]
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setBackgroundResource(R.drawable.bg_chip)
                setPadding((11 * density).roundToInt(), (8 * density).roundToInt(), (11 * density).roundToInt(), (8 * density).roundToInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (7 * density).roundToInt() }
                setOnClickListener { setScrubbedHour(hIdx.toDouble(), updateView = true) }
            }
            card.addView(pixelLabel(if (offset == 0) "NOW" else PixelWeatherEngine.shortHourLabel(hIdx, global.use24h), 10f, R.color.text_secondary, mono = true))
            card.addView(pixelLabel(weatherEmoji(item.condition, hIdx, day.sunrise, day.sunset), 15f, R.color.text_primary).apply {
                setPadding(0, (3 * density).roundToInt(), 0, (2 * density).roundToInt())
            })
            card.addView(pixelLabel("${item.temp.roundToInt()}°", 13f, R.color.text_primary, bold = true, mono = true))
            card.addView(pixelLabel(if (item.precipProb > 0) "${item.precipProb}%" else "—", 10f, R.color.accent_teal, mono = true))
            hourlyStripContainer.addView(card)
        }

        dailyForecastContainer.removeAllViews()
        if (fc.daily.isEmpty()) {
            dailyForecastContainer.addView(pixelLabel("Tap ↻ Sync to load 7-day forecast", 12f, R.color.text_secondary))
            return
        }

        val inFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val outFmt = SimpleDateFormat("EEE, d MMM", Locale.US)

        fc.daily.forEachIndexed { idx, d ->
            val dayLabel = if (idx == 0) "Today" else try { outFmt.format(inFmt.parse(d.dateIso)!!) } catch (_: Exception) { d.dateIso }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (7 * density).roundToInt(), 0, (7 * density).roundToInt())
            }
            row.addView(pixelLabel(dayLabel, 13f, R.color.text_primary, bold = idx == 0, mono = true).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f)
            })
            row.addView(pixelLabel("${weatherEmoji(d.condition, 12, 6.0, 18.0)} ${d.condition.key.replace('-', ' ')}", 12f, R.color.text_secondary).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f)
            })
            row.addView(pixelLabel(if (d.precipProbMax > 0) "💧${d.precipProbMax}%" else "", 11f, R.color.accent_teal, mono = true).apply {
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.7f)
            })
            val lo = fc.tempInUnit(d.minTempC, global.useFahrenheit).roundToInt()
            val hi = fc.tempInUnit(d.maxTempC, global.useFahrenheit).roundToInt()
            row.addView(pixelLabel("$lo° / $hi°", 13f, R.color.accent_gold, bold = true, mono = true).apply {
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f)
            })
            dailyForecastContainer.addView(row)
        }
    }

    private fun weatherEmoji(c: WeatherCondition, hour: Int, sunrise: Double, sunset: Double): String {
        val isNight = hour < sunrise || hour >= sunset
        return when (c) {
            WeatherCondition.CLEAR -> if (isNight) "☾" else "☀"
            WeatherCondition.PARTLY_CLOUDY -> if (isNight) "☁" else "⛅"
            WeatherCondition.CLOUDY -> "☁"
            WeatherCondition.RAIN -> "☂"
            WeatherCondition.STORM -> "⚡"
            WeatherCondition.SNOW -> "❄"
            WeatherCondition.FOG -> "≈"
            WeatherCondition.WIND -> "≋"
        }
    }

    private fun renderStudioPreviewAsync() {
        val fc = currentForecast ?: return
        val (wDp, hDp) = when (previewSizePreset) {
            0 -> 165 to 165
            2 -> 320 to 250
            else -> 320 to 160
        }
        val cfg = WidgetConfig(
            appWidgetId = -1,
            cityId = fc.cityId,
            useFahrenheit = global.useFahrenheit,
            use24h = global.use24h,
            showGround = global.showGround,
            paletteTheme = global.paletteTheme,
            animatedWidget = true,
            showBarStrip = false,
            showHourlyStrip = false,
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
        val density = resources.displayMetrics.density.coerceIn(1.5f, 2.5f)
        val hr = scrubbedHour
        studioPreviewJob?.cancel()
        studioPreviewJob = scope.launch {
            val bmp = withContext(Dispatchers.Default) {
                PixelWeatherRenderer.renderWidgetBitmap(fc, cfg, wDp, hDp, density, hourOverride = hr)
            }
            if (!isDestroyed) ivWidgetPreview.setImageBitmap(bmp)
        }
    }

    private fun requestPinHomeScreenWidget() {
        val mgr = AppWidgetManager.getInstance(this)
        val provider = ComponentName(this, PixelWeatherWidgetProvider::class.java)
        if (mgr.isRequestPinAppWidgetSupported) {
            mgr.requestPinAppWidget(provider, null, null)
            Toast.makeText(this, "Confirm on your home screen to place Pixel Weather!", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Long-press your home screen → Widgets → Pixel Weather.", Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshActiveWidgetsList() {
        activeWidgetsContainer.removeAllViews()
        val mgr = AppWidgetManager.getInstance(this)
        val ids = mgr.getAppWidgetIds(ComponentName(this, PixelWeatherWidgetProvider::class.java))
        val density = resources.displayMetrics.density

        if (ids.isEmpty()) {
            activeWidgetsContainer.addView(
                pixelLabel("No home-screen widgets placed yet. Tap Pin Widget or add Pixel Weather from Widgets.", 12f, R.color.text_secondary)
            )
            return
        }

        for (id in ids) {
            val cfg = store.getWidgetConfig(id)
            val city = store.getCity(cfg.cityId)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (8 * density).roundToInt(), 0, (8 * density).roundToInt())
            }
            val unit = if (cfg.useFahrenheit) "°F" else "°C"
            val mode = if (cfg.animatedWidget) "Anim" else "Static"
            val ref = if (cfg.refreshMinutes > 0) "${cfg.refreshMinutes}m" else "Manual"
            row.addView(pixelLabel("${city.displayLabel} · $unit · $mode · $ref", 12.5f, R.color.text_primary, mono = true).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(pixelLabel("Edit", 12f, R.color.accent_gold).apply {
                setPadding((12 * density).roundToInt(), (6 * density).roundToInt(), (12 * density).roundToInt(), (6 * density).roundToInt())
                setBackgroundResource(R.drawable.bg_chip)
                setOnClickListener {
                    startActivity(Intent(this@MainActivity, WidgetConfigActivity::class.java)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
                }
            })
            activeWidgetsContainer.addView(row)
        }
    }

    private fun showAddCityDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_add_city, null)
        val etQuery = view.findViewById<EditText>(R.id.et_city_query)
        val btnSearch = view.findViewById<TextView>(R.id.btn_search_city)
        val tvSearchStatus = view.findViewById<TextView>(R.id.tv_search_status)
        val lvResults = view.findViewById<ListView>(R.id.lv_city_results)

        var results: List<SavedCity> = emptyList()
        val dialog = PixelUi.showPanel(this, view)

        fun runSearch() {
            val q = etQuery.text.toString().trim()
            if (q.length < 2) { tvSearchStatus.text = "Type at least 2 characters"; return }
            tvSearchStatus.text = "Searching Open-Meteo…"
            scope.launch {
                results = repo.searchCities(q)
                tvSearchStatus.text = if (results.isEmpty()) "No cities found for '$q'" else "Tap a city to add:"
                lvResults.adapter = PixelUi.cityAdapter(
                    this@MainActivity,
                    results.map { c -> if (c.subtitle.isNotBlank()) "${c.name} (${c.subtitle})" else c.name }
                )
            }
        }

        btnSearch.setOnClickListener { runSearch() }
        etQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { runSearch(); true } else false
        }
        lvResults.setOnItemClickListener { _, _, pos, _ ->
            val picked = results.getOrNull(pos) ?: return@setOnItemClickListener
            store.addOrUpdateCity(picked)
            global = global.copy(activeCityId = picked.id)
            store.saveGlobalSettings(global)
            rebuildCitiesBar()
            loadCityForecast(picked.id, forceRefresh = true)
            dialog.dismiss()
        }
        dialog.show()
    }
}
