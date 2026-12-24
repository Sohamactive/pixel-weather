package com.soham.pixelweather.ui

import android.Manifest
import android.app.AlertDialog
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
    private lateinit var activeWidgetsContainer: LinearLayout

    private var global = GlobalSettings()
    private var currentForecast: WeatherForecast? = null
    private var scrubbedHour = 12.0
    private var previewSizePreset = 1 // 0=2x2, 1=4x2, 2=4x3
    private var updatingSeekProgrammatically = false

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
        refreshActiveWidgetsList()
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
        activeWidgetsContainer = findViewById(R.id.active_widgets_container)
    }

    private fun setupListeners() {
        findViewById<TextView>(R.id.btn_refresh).setOnClickListener {
            loadCityForecast(global.activeCityId, forceRefresh = true)
        }

        findViewById<TextView>(R.id.btn_now).setOnClickListener {
            val fc = currentForecast ?: return@setOnClickListener
            setScrubbedHour(fc.currentHour, updateView = true)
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
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        btnPreview2x2.setOnClickListener { selectPreviewPreset(0) }
        btnPreview4x2.setOnClickListener { selectPreviewPreset(1) }
        btnPreview4x3.setOnClickListener { selectPreviewPreset(2) }

        btnToggleUnit.setOnClickListener {
            global = global.copy(useFahrenheit = !global.useFahrenheit)
            store.saveGlobalSettings(global)
            updateGlobalToggleLabels()
            applyForecastToUi()
        }
        btnToggleClock.setOnClickListener {
            global = global.copy(use24h = !global.use24h)
            store.saveGlobalSettings(global)
            updateGlobalToggleLabels()
            applyForecastToUi()
        }
        btnToggleGround.setOnClickListener {
            global = global.copy(showGround = !global.showGround)
            store.saveGlobalSettings(global)
            updateGlobalToggleLabels()
            applyForecastToUi()
        }

        findViewById<TextView>(R.id.btn_pin_widget).setOnClickListener {
            requestPinHomeScreenWidget()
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
        renderStudioPreview()
    }

    private fun updateGlobalToggleLabels() {
        btnToggleUnit.text = if (global.useFahrenheit) "Unit: °F" else "Unit: °C"
        btnToggleClock.text = if (global.use24h) "Clock: 24h" else "Clock: 12h"
        btnToggleGround.text = if (global.showGround) "Ground: On" else "Ground: Off"
    }

    private fun rebuildCitiesBar() {
        citiesBar.removeAllViews()
        val density = resources.displayMetrics.density
        val cities = store.getCities()

        for (c in cities) {
            val selected = c.id == global.activeCityId
            val chip = TextView(this).apply {
                text = if (c.isGps) "◎ GPS" else c.name
                textSize = 13f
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
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("Remove ${c.name}?")
                            .setPositiveButton("Remove") { _, _ ->
                                val remaining = store.removeCity(c.id)
                                if (global.activeCityId == c.id) {
                                    global = global.copy(activeCityId = remaining.first().id)
                                    store.saveGlobalSettings(global)
                                    loadCityForecast(global.activeCityId, forceRefresh = false)
                                }
                                rebuildCitiesBar()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                        true
                    }
                }
            }
            citiesBar.addView(chip)
        }

        val addChip = TextView(this).apply {
            text = getString(R.string.add_city)
            textSize = 13f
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
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION),
                REQ_LOCATION
            )
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOCATION && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            if (global.activeCityId == WidgetConfig.GPS_CITY_ID) {
                loadCityForecast(WidgetConfig.GPS_CITY_ID, forceRefresh = true)
            }
        }
    }

    private fun loadCityForecast(cityId: String, forceRefresh: Boolean) {
        val city = store.getCity(cityId)
        val cached = repo.getCachedForecast(city.id) ?: WeatherRepository.fallbackForecast(city)
        currentForecast = cached
        scrubbedHour = cached.currentHour
        applyForecastToUi(snapHour = cached.currentHour)
        tvStatus.text = if (forceRefresh) "Syncing ${city.name}…" else "Cached · ${city.name}"

        scope.launch {
            val fresh = repo.fetchForecastForCity(city.id, forceRefresh = forceRefresh)
            currentForecast = fresh
            scrubbedHour = fresh.currentHour
            applyForecastToUi(snapHour = fresh.currentHour)
            tvStatus.text = if (fresh.fetchedAtMillis > 0L) {
                "Live · ${fresh.cityName} (Open-Meteo)"
            } else {
                "Offline preview · ${fresh.cityName}"
            }
        }
    }

    private fun applyForecastToUi(snapHour: Double? = null) {
        val fc = currentForecast ?: return
        pixelView.setWeatherData(
            fc = fc,
            fahrenheit = global.useFahrenheit,
            clock24h = global.use24h,
            ground = global.showGround,
            snapHour = snapHour
        )
        setScrubbedHour(snapHour ?: scrubbedHour, updateView = false)

        val u = if (global.useFahrenheit) "°F" else "°C"
        val hi = fc.highTemp(global.useFahrenheit).roundToInt()
        val lo = fc.lowTemp(global.useFahrenheit).roundToInt()
        val wind = fc.currentWindKmh.roundToInt()
        val sr = fc.sunrise.substringAfter("T", fc.sunrise).take(5)
        val ss = fc.sunset.substringAfter("T", fc.sunset).take(5)
        tvDayMeta.text = "H: $hi$u  L: $lo$u  ·  Wind: $wind km/h  ·  ☀ $sr / ☾ $ss"

        renderHourlyAndDailyStats(fc)
        renderStudioPreview()
    }

    private fun setScrubbedHour(h: Double, updateView: Boolean) {
        val fc = currentForecast ?: return
        scrubbedHour = h.coerceIn(0.0, 23.9)
        if (updateView) pixelView.setTargetHour(scrubbedHour)

        updatingSeekProgrammatically = true
        seekHour.progress = (scrubbedHour * 10.0).roundToInt().coerceIn(0, 230)
        updatingSeekProgrammatically = false

        val day = PixelWeatherEngine.createDay(
            fc.hourlyInUnit(global.useFahrenheit),
            fc.sunrise,
            fc.sunset,
            global.useFahrenheit
        )
        val cond = PixelWeatherEngine.conditionLabel(day, scrubbedHour, global.use24h)
        val temp = day.temp(scrubbedHour).roundToInt()
        val unitStr = if (global.useFahrenheit) "°F" else "°C"
        val timeStr = PixelWeatherEngine.timeLabel(scrubbedHour, global.use24h)
        tvScrubInfo.text = "$timeStr  •  $cond  •  $temp$unitStr"

        renderSelectedHourStatsGrid(fc, day)
        renderStudioPreview()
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
        val sr = fc.sunrise.substringAfter("T", fc.sunrise).take(5)
        val ss = fc.sunset.substringAfter("T", fc.sunset).take(5)
        val uv = fc.daily.firstOrNull()?.uvIndexMax?.let { String.format(Locale.US, "%.1f", it) } ?: "--"

        val cards = listOf(
            "FEELS LIKE" to "${hr.feelsLike.roundToInt()}$u",
            "HIGH / LOW" to "$hi° / $lo°",
            "HUMIDITY" to "${hr.humidity}%",
            "WIND" to "${hr.windKmh.roundToInt()} km/h",
            "RAIN CHANCE" to "${hr.precipProb}%",
            "SUN · UV" to "$sr–$ss · UV $uv"
        )

        for (rowIdx in 0 until 3) {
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
                val tvLbl = TextView(this).apply {
                    text = label
                    textSize = 10f
                    typeface = Typeface.MONOSPACE
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                }
                val tvVal = TextView(this).apply {
                    text = value
                    textSize = 14f
                    typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                    setPadding(0, (3 * density).roundToInt(), 0, 0)
                }
                cell.addView(tvLbl)
                cell.addView(tvVal)
                row.addView(cell)
            }
            statsGrid.addView(row)
        }
    }

    private fun renderHourlyAndDailyStats(fc: WeatherForecast) {
        val density = resources.displayMetrics.density
        val hourly = fc.hourlyInUnit(global.useFahrenheit)
        val day = PixelWeatherEngine.createDay(hourly, fc.sunrise, fc.sunset, global.useFahrenheit)

        // 1. Next 24 Hours Horizontal Strip
        hourlyStripContainer.removeAllViews()
        val startH = floor(fc.currentHour).toInt().coerceIn(0, maxOf(0, hourly.size - 1))
        for (offset in 0 until minOf(18, hourly.size)) {
            val hIdx = (startH + offset) % hourly.size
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
            val tvH = TextView(this).apply {
                text = if (offset == 0) "NOW" else PixelWeatherEngine.shortHourLabel(hIdx, global.use24h)
                textSize = 10f
                typeface = Typeface.MONOSPACE
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
            }
            val tvSym = TextView(this).apply {
                text = weatherEmoji(item.condition, hIdx, day.sunrise, day.sunset)
                textSize = 15f
                setPadding(0, (3 * density).roundToInt(), 0, (2 * density).roundToInt())
            }
            val tvT = TextView(this).apply {
                text = "${item.temp.roundToInt()}°"
                textSize = 13f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            }
            val tvP = TextView(this).apply {
                text = if (item.precipProb > 0) "${item.precipProb}%" else "—"
                textSize = 10f
                typeface = Typeface.MONOSPACE
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_teal))
            }
            card.addView(tvH)
            card.addView(tvSym)
            card.addView(tvT)
            card.addView(tvP)
            hourlyStripContainer.addView(card)
        }

        // 2. 7-Day Forecast List
        dailyForecastContainer.removeAllViews()
        if (fc.daily.isEmpty()) {
            val empty = TextView(this).apply {
                text = "Tap ↻ Sync to load 7-day forecast"
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
            }
            dailyForecastContainer.addView(empty)
            return
        }

        val inFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val outFmt = SimpleDateFormat("EEE, d MMM", Locale.US)

        fc.daily.forEachIndexed { idx, d ->
            val dayLabel = if (idx == 0) "Today" else try {
                outFmt.format(inFmt.parse(d.dateIso)!!)
            } catch (_: Exception) { d.dateIso }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (7 * density).roundToInt(), 0, (7 * density).roundToInt())
            }
            val tvDay = TextView(this).apply {
                text = dayLabel
                textSize = 13f
                typeface = Typeface.create(Typeface.MONOSPACE, if (idx == 0) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f)
            }
            val tvCond = TextView(this).apply {
                text = "${weatherEmoji(d.condition, 12, 6.0, 18.0)} ${d.condition.key.replace('-', ' ')}"
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f)
            }
            val tvRain = TextView(this).apply {
                text = if (d.precipProbMax > 0) "💧${d.precipProbMax}%" else ""
                textSize = 11f
                typeface = Typeface.MONOSPACE
                gravity = Gravity.END
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_teal))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.7f)
            }
            val lo = fc.tempInUnit(d.minTempC, global.useFahrenheit).roundToInt()
            val hi = fc.tempInUnit(d.maxTempC, global.useFahrenheit).roundToInt()
            val tvRange = TextView(this).apply {
                text = "$lo° / $hi°"
                textSize = 13f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                gravity = Gravity.END
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_gold))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f)
            }
            row.addView(tvDay)
            row.addView(tvCond)
            row.addView(tvRain)
            row.addView(tvRange)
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

    private fun renderStudioPreview() {
        val fc = currentForecast ?: return
        val (wDp, hDp) = when (previewSizePreset) {
            0 -> 165 to 165   // 2x2 Compact
            2 -> 320 to 250   // 4x3 Clean Minimal
            else -> 320 to 160 // 4x2 Classic
        }
        val cfg = WidgetConfig(
            appWidgetId = -1,
            cityId = fc.cityId,
            useFahrenheit = global.useFahrenheit,
            use24h = global.use24h,
            showGround = global.showGround,
            showHourlyStrip = false,
            showHiLoWind = false,
            showTimeBadge = false
        )
        val bmp = PixelWeatherRenderer.renderWidgetBitmap(
            forecast = fc,
            config = cfg,
            widthDp = wDp,
            heightDp = hDp,
            density = resources.displayMetrics.density.coerceIn(1.5f, 3f),
            hourOverride = scrubbedHour
        )
        ivWidgetPreview.setImageBitmap(bmp)
    }

    private fun requestPinHomeScreenWidget() {
        val mgr = AppWidgetManager.getInstance(this)
        val provider = ComponentName(this, PixelWeatherWidgetProvider::class.java)
        if (mgr.isRequestPinAppWidgetSupported) {
            mgr.requestPinAppWidget(provider, null, null)
            Toast.makeText(this, "Confirm on your home screen to place Pixel Weather!", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(
                this,
                "Long-press your home screen → Widgets → Pixel Weather to place a widget.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun refreshActiveWidgetsList() {
        activeWidgetsContainer.removeAllViews()
        val mgr = AppWidgetManager.getInstance(this)
        val ids = mgr.getAppWidgetIds(ComponentName(this, PixelWeatherWidgetProvider::class.java))
        val density = resources.displayMetrics.density

        if (ids.isEmpty()) {
            val empty = TextView(this).apply {
                text = "No home-screen widgets placed yet. Tap 'Pin Widget to Home Screen' above or add Pixel Weather from your launcher's Widgets drawer."
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
            }
            activeWidgetsContainer.addView(empty)
            return
        }

        for (id in ids) {
            val cfg = store.getWidgetConfig(id)
            val city = store.getCity(cfg.cityId)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (8 * density).roundToInt(), 0, (8 * density).roundToInt())
            }
            val info = TextView(this).apply {
                val unit = if (cfg.useFahrenheit) "°F" else "°C"
                val ref = if (cfg.refreshMinutes > 0) "${cfg.refreshMinutes}m" else "Manual"
                text = "${city.displayLabel}  ·  $unit  ·  $ref  (#$id)"
                textSize = 13f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btnEdit = TextView(this).apply {
                text = "Configure"
                textSize = 12f
                setPadding((12 * density).roundToInt(), (6 * density).roundToInt(), (12 * density).roundToInt(), (6 * density).roundToInt())
                setBackgroundResource(R.drawable.bg_chip)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_gold))
                setOnClickListener {
                    val i = Intent(this@MainActivity, WidgetConfigActivity::class.java)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    startActivity(i)
                }
            }
            row.addView(info)
            row.addView(btnEdit)
            activeWidgetsContainer.addView(row)
        }
    }

    private fun showAddCityDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_add_city, null)
        val etQuery = view.findViewById<EditText>(R.id.et_city_query)
        val btnSearch = view.findViewById<TextView>(R.id.btn_search_city)
        val tvStatus = view.findViewById<TextView>(R.id.tv_search_status)
        val lvResults = view.findViewById<ListView>(R.id.lv_city_results)

        var results: List<SavedCity> = emptyList()
        val dialog = AlertDialog.Builder(this).setView(view).create()

        fun runSearch() {
            val q = etQuery.text.toString().trim()
            if (q.length < 2) {
                tvStatus.text = "Type at least 2 characters"
                return
            }
            tvStatus.text = "Searching Open-Meteo…"
            scope.launch {
                results = repo.searchCities(q)
                tvStatus.text = if (results.isEmpty()) "No cities found for '$q'" else "Tap a city to add:"
                lvResults.adapter = ArrayAdapter(
                    this@MainActivity,
                    android.R.layout.simple_list_item_1,
                    results.map { c -> if (c.subtitle.isNotBlank()) "${c.name} (${c.subtitle})" else c.name }
                )
            }
        }

        btnSearch.setOnClickListener { runSearch() }
        etQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runSearch(); true
            } else false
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
