package com.soham.pixelweather.ui

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import com.soham.pixelweather.R
import com.soham.pixelweather.data.*
import com.soham.pixelweather.engine.PixelWeatherRenderer
import com.soham.pixelweather.widget.PixelWeatherWidgetProvider
import com.soham.pixelweather.widget.WeatherUpdateWorker
import kotlinx.coroutines.*

class WidgetConfigActivity : AppCompatActivity() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var previewJob: Job? = null
    private lateinit var store: WidgetPrefsStore
    private lateinit var repo: WeatherRepository

    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var cities: List<SavedCity> = emptyList()
    private var previewForecast: WeatherForecast? = null

    private lateinit var ivPreview: ImageView
    private lateinit var spinnerLocation: Spinner
    private lateinit var rgUnit: RadioGroup
    private lateinit var rgClock: RadioGroup
    private lateinit var rgCorners: RadioGroup
    private lateinit var rgScale: RadioGroup
    private lateinit var spinnerRefresh: Spinner
    private lateinit var spinnerPalette: Spinner
    private lateinit var swAnimated: SwitchCompat
    private lateinit var swGround: SwitchCompat
    private lateinit var cbShowCity: CheckBox
    private lateinit var cbShowTemp: CheckBox
    private lateinit var cbShowFeels: CheckBox
    private lateinit var cbShowHiLo: CheckBox
    private lateinit var cbShowWind: CheckBox
    private lateinit var cbShowHumidity: CheckBox
    private lateinit var cbShowRain: CheckBox
    private lateinit var cbShowAqi: CheckBox
    private lateinit var cbShowTime: CheckBox

    private val refreshOptions = listOf(
        15 to "Every 15 minutes (Auto)",
        30 to "Every 30 minutes",
        60 to "Every 1 hour",
        120 to "Every 2 hours",
        0 to "Manual only"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)
        setContentView(R.layout.activity_widget_config)

        appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        val widgetInfo = AppWidgetManager.getInstance(this).getAppWidgetInfo(appWidgetId)
        if (widgetInfo != null && widgetInfo.provider.className != PixelWeatherWidgetProvider::class.java.name) {
            finish()
            return
        }

        store = WidgetPrefsStore(this)
        repo = WeatherRepository(this)

        ivPreview = findViewById(R.id.iv_config_preview)
        spinnerLocation = findViewById(R.id.spinner_location)
        rgUnit = findViewById(R.id.rg_unit)
        rgClock = findViewById(R.id.rg_clock)
        rgCorners = findViewById(R.id.rg_corners)
        rgScale = findViewById(R.id.rg_pixel_scale)
        spinnerRefresh = findViewById(R.id.spinner_refresh)
        spinnerPalette = findViewById(R.id.spinner_palette)
        swAnimated = findViewById(R.id.sw_animated_widget)
        swGround = findViewById(R.id.sw_ground)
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

        val existing = store.getWidgetConfig(appWidgetId)
        bindRefreshSpinner(existing.refreshMinutes)
        bindPaletteSpinner(existing.paletteTheme)
        bindCitiesSpinner(existing.cityId)

        rgUnit.check(if (existing.useFahrenheit) R.id.rb_f else R.id.rb_c)
        rgClock.check(if (existing.use24h) R.id.rb_24h else R.id.rb_12h)
        rgCorners.check(
            when (existing.cornerStyle) {
                CornerStyle.SHARP -> R.id.rb_sharp
                CornerStyle.MEDIUM -> R.id.rb_medium
                CornerStyle.ROUNDED -> R.id.rb_rounded
            }
        )
        rgScale.check(if (existing.pixelScale == PixelScale.CHUNKY) R.id.rb_chunky else R.id.rb_crisp)
        swAnimated.isChecked = existing.animatedWidget
        swGround.isChecked = existing.showGround
        cbShowCity.isChecked = existing.showCityCondition
        cbShowTemp.isChecked = existing.showTemperature
        cbShowFeels.isChecked = existing.showFeelsLike
        cbShowHiLo.isChecked = existing.showHiLo
        cbShowWind.isChecked = existing.showWind
        cbShowHumidity.isChecked = existing.showHumidity
        cbShowRain.isChecked = existing.showRainChance
        cbShowAqi.isChecked = existing.showAqi
        cbShowTime.isChecked = existing.showLocalTime

        val redraw = { updatePreviewBitmapAsync() }
        rgUnit.setOnCheckedChangeListener { _, _ -> redraw() }
        rgClock.setOnCheckedChangeListener { _, _ -> redraw() }
        rgCorners.setOnCheckedChangeListener { _, _ -> redraw() }
        rgScale.setOnCheckedChangeListener { _, _ -> redraw() }
        swAnimated.setOnCheckedChangeListener { _, _ -> redraw() }
        swGround.setOnCheckedChangeListener { _, _ -> redraw() }
        listOf(
            cbShowCity, cbShowTemp, cbShowFeels, cbShowHiLo, cbShowWind,
            cbShowHumidity, cbShowRain, cbShowAqi, cbShowTime
        ).forEach { it.setOnCheckedChangeListener { _, _ -> redraw() } }

        spinnerLocation.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                loadPreviewForecastForSelectedCity()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        spinnerPalette.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                updatePreviewBitmapAsync()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        findViewById<TextView>(R.id.btn_config_add_city).setOnClickListener { showAddCityDialog() }
        findViewById<TextView>(R.id.btn_save_widget).setOnClickListener { saveAndFinish() }

        loadPreviewForecastForSelectedCity()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun bindPaletteSpinner(selected: PaletteTheme) {
        spinnerPalette.adapter = PixelUi.spinnerAdapter(this, PaletteTheme.entries.map { it.label })
        val idx = PaletteTheme.entries.indexOf(selected).takeIf { it >= 0 } ?: 0
        spinnerPalette.setSelection(idx)
    }

    private fun bindRefreshSpinner(selectedMinutes: Int) {
        spinnerRefresh.adapter = PixelUi.spinnerAdapter(this, refreshOptions.map { it.second })
        val idx = refreshOptions.indexOfFirst { it.first == selectedMinutes }.takeIf { it >= 0 } ?: 0
        spinnerRefresh.setSelection(idx)
    }

    private fun bindCitiesSpinner(selectedCityId: String) {
        cities = store.getCities()
        spinnerLocation.adapter = PixelUi.spinnerAdapter(
            this,
            cities.map { c ->
                if (c.isGps) "GPS (Current Location)"
                else if (c.subtitle.isNotBlank()) "${c.name} — ${c.subtitle}" else c.name
            }
        )
        val idx = cities.indexOfFirst { it.id == selectedCityId }.takeIf { it >= 0 } ?: 0
        spinnerLocation.setSelection(idx)
    }

    private fun buildCurrentConfig(): WidgetConfig {
        val selectedCity = cities.getOrNull(spinnerLocation.selectedItemPosition) ?: cities.first()
        val refreshMin = refreshOptions.getOrNull(spinnerRefresh.selectedItemPosition)?.first ?: 15
        val corner = when (rgCorners.checkedRadioButtonId) {
            R.id.rb_sharp -> CornerStyle.SHARP
            R.id.rb_rounded -> CornerStyle.ROUNDED
            else -> CornerStyle.MEDIUM
        }
        val scale = if (rgScale.checkedRadioButtonId == R.id.rb_chunky) PixelScale.CHUNKY else PixelScale.CRISP
        val theme = PaletteTheme.entries.getOrNull(spinnerPalette.selectedItemPosition) ?: PaletteTheme.DYNAMIC_SKY
        return WidgetConfig(
            appWidgetId = appWidgetId,
            cityId = selectedCity.id,
            useFahrenheit = rgUnit.checkedRadioButtonId == R.id.rb_f,
            use24h = rgClock.checkedRadioButtonId == R.id.rb_24h,
            showGround = swGround.isChecked,
            animatedWidget = swAnimated.isChecked,
            showBarStrip = false,
            showHourlyStrip = false,
            showHiLoWind = cbShowHiLo.isChecked && cbShowWind.isChecked,
            showTimeBadge = cbShowTime.isChecked,
            showCityCondition = cbShowCity.isChecked,
            showTemperature = cbShowTemp.isChecked,
            showFeelsLike = cbShowFeels.isChecked,
            showHiLo = cbShowHiLo.isChecked,
            showWind = cbShowWind.isChecked,
            showHumidity = cbShowHumidity.isChecked,
            showRainChance = cbShowRain.isChecked,
            showAqi = cbShowAqi.isChecked,
            showLocalTime = cbShowTime.isChecked,
            cornerStyle = corner,
            pixelScale = scale,
            refreshMinutes = refreshMin,
            paletteTheme = theme
        )
    }

    private fun loadPreviewForecastForSelectedCity() {
        val selectedCity = cities.getOrNull(spinnerLocation.selectedItemPosition) ?: return
        previewForecast = repo.getCachedForecast(selectedCity.id) ?: WeatherRepository.fallbackForecast(selectedCity)
        updatePreviewBitmapAsync()
        scope.launch {
            previewForecast = repo.fetchForecastForCity(selectedCity.id, forceRefresh = false)
            updatePreviewBitmapAsync()
        }
    }

    private fun updatePreviewBitmapAsync() {
        val fc = previewForecast ?: return
        val cfg = buildCurrentConfig()
        val density = resources.displayMetrics.density.coerceIn(1.5f, 2.5f)
        previewJob?.cancel()
        previewJob = scope.launch {
            val bmp = withContext(Dispatchers.Default) {
                PixelWeatherRenderer.renderWidgetBitmap(fc, cfg, 300, 165, density)
            }
            if (!isDestroyed) ivPreview.setImageBitmap(bmp)
        }
    }

    private fun showAddCityDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_add_city, null)
        val etQuery = view.findViewById<EditText>(R.id.et_city_query)
        val btnSearch = view.findViewById<TextView>(R.id.btn_search_city)
        val tvStatus = view.findViewById<TextView>(R.id.tv_search_status)
        val lvResults = view.findViewById<ListView>(R.id.lv_city_results)

        var results: List<SavedCity> = emptyList()
        val dialog = PixelUi.showPanel(this, view)

        fun runSearch() {
            val q = etQuery.text.toString().trim()
            if (q.length < 2) { tvStatus.text = "Type at least 2 characters"; return }
            tvStatus.text = "Searching Open-Meteo…"
            scope.launch {
                results = repo.searchCities(q)
                tvStatus.text = if (results.isEmpty()) "No cities found for '$q'" else "Tap a city to select it:"
                lvResults.adapter = PixelUi.cityAdapter(
                    this@WidgetConfigActivity,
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
            bindCitiesSpinner(picked.id)
            loadPreviewForecastForSelectedCity()
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun saveAndFinish() {
        val cfg = buildCurrentConfig()
        store.saveWidgetConfig(cfg)
        WeatherUpdateWorker.schedulePeriodicForWidget(this, appWidgetId)

        val mgr = AppWidgetManager.getInstance(this)
        PixelWeatherWidgetProvider.drawCachedWidget(this, mgr, appWidgetId, isSyncing = true)
        WeatherUpdateWorker.enqueueImmediate(this, appWidgetId)

        setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
        finish()
    }
}
