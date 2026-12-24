package com.soham.pixelweather.ui

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.soham.pixelweather.R
import com.soham.pixelweather.data.*
import com.soham.pixelweather.engine.PixelWeatherRenderer
import com.soham.pixelweather.widget.PixelWeatherWidgetProvider
import com.soham.pixelweather.widget.WeatherUpdateWorker
import kotlinx.coroutines.*

class WidgetConfigActivity : AppCompatActivity() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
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
    private lateinit var swGround: Switch
    private lateinit var swHourly: Switch
    private lateinit var swHiLo: Switch
    private lateinit var swTimeBadge: Switch

    private val refreshOptions = listOf(
        15 to "Every 15 minutes",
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

        store = WidgetPrefsStore(this)
        repo = WeatherRepository(this)

        ivPreview = findViewById(R.id.iv_config_preview)
        spinnerLocation = findViewById(R.id.spinner_location)
        rgUnit = findViewById(R.id.rg_unit)
        rgClock = findViewById(R.id.rg_clock)
        rgCorners = findViewById(R.id.rg_corners)
        rgScale = findViewById(R.id.rg_pixel_scale)
        spinnerRefresh = findViewById(R.id.spinner_refresh)
        swGround = findViewById(R.id.sw_ground)
        swHourly = findViewById(R.id.sw_hourly_strip)
        swHiLo = findViewById(R.id.sw_hilo_wind)
        swTimeBadge = findViewById(R.id.sw_time_badge)

        val existing = store.getWidgetConfig(appWidgetId)
        bindRefreshSpinner(existing.refreshMinutes)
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
        swGround.isChecked = existing.showGround
        swHourly.isChecked = existing.showHourlyStrip
        swHiLo.isChecked = existing.showHiLoWind
        swTimeBadge.isChecked = existing.showTimeBadge

        val redraw = { updatePreviewBitmap() }
        rgUnit.setOnCheckedChangeListener { _, _ -> redraw() }
        rgClock.setOnCheckedChangeListener { _, _ -> redraw() }
        rgCorners.setOnCheckedChangeListener { _, _ -> redraw() }
        rgScale.setOnCheckedChangeListener { _, _ -> redraw() }
        swGround.setOnCheckedChangeListener { _, _ -> redraw() }
        swHourly.setOnCheckedChangeListener { _, _ -> redraw() }
        swHiLo.setOnCheckedChangeListener { _, _ -> redraw() }
        swTimeBadge.setOnCheckedChangeListener { _, _ -> redraw() }

        spinnerLocation.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                loadPreviewForecastForSelectedCity()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        findViewById<TextView>(R.id.btn_config_add_city).setOnClickListener {
            showAddCityDialog()
        }

        findViewById<TextView>(R.id.btn_save_widget).setOnClickListener {
            saveAndFinish()
        }

        loadPreviewForecastForSelectedCity()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun bindRefreshSpinner(selectedMinutes: Int) {
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            refreshOptions.map { it.second }
        )
        spinnerRefresh.adapter = adapter
        val idx = refreshOptions.indexOfFirst { it.first == selectedMinutes }.takeIf { it >= 0 } ?: 1
        spinnerRefresh.setSelection(idx)
    }

    private fun bindCitiesSpinner(selectedCityId: String) {
        cities = store.getCities()
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            cities.map { c ->
                if (c.isGps) "GPS (Current Location)"
                else if (c.subtitle.isNotBlank()) "${c.name} — ${c.subtitle}" else c.name
            }
        )
        spinnerLocation.adapter = adapter
        val idx = cities.indexOfFirst { it.id == selectedCityId }.takeIf { it >= 0 } ?: 0
        spinnerLocation.setSelection(idx)
    }

    private fun buildCurrentConfig(): WidgetConfig {
        val selectedCity = cities.getOrNull(spinnerLocation.selectedItemPosition) ?: cities.first()
        val refreshMin = refreshOptions.getOrNull(spinnerRefresh.selectedItemPosition)?.first ?: 30
        val corner = when (rgCorners.checkedRadioButtonId) {
            R.id.rb_sharp -> CornerStyle.SHARP
            R.id.rb_rounded -> CornerStyle.ROUNDED
            else -> CornerStyle.MEDIUM
        }
        val scale = if (rgScale.checkedRadioButtonId == R.id.rb_chunky) PixelScale.CHUNKY else PixelScale.CRISP
        return WidgetConfig(
            appWidgetId = appWidgetId,
            cityId = selectedCity.id,
            useFahrenheit = rgUnit.checkedRadioButtonId == R.id.rb_f,
            use24h = rgClock.checkedRadioButtonId == R.id.rb_24h,
            showGround = swGround.isChecked,
            showHourlyStrip = swHourly.isChecked,
            showHiLoWind = swHiLo.isChecked,
            showTimeBadge = swTimeBadge.isChecked,
            cornerStyle = corner,
            pixelScale = scale,
            refreshMinutes = refreshMin
        )
    }

    private fun loadPreviewForecastForSelectedCity() {
        val selectedCity = cities.getOrNull(spinnerLocation.selectedItemPosition) ?: return
        previewForecast = repo.getCachedForecast(selectedCity.id) ?: WeatherRepository.fallbackForecast(selectedCity)
        updatePreviewBitmap()
        scope.launch {
            val fresh = repo.fetchForecastForCity(selectedCity.id, forceRefresh = false)
            previewForecast = fresh
            updatePreviewBitmap()
        }
    }

    private fun updatePreviewBitmap() {
        val fc = previewForecast ?: return
        val cfg = buildCurrentConfig()
        val bmp = PixelWeatherRenderer.renderWidgetBitmap(
            forecast = fc,
            config = cfg,
            widthDp = 300,
            heightDp = 165,
            density = resources.displayMetrics.density.coerceIn(1.5f, 3f)
        )
        ivPreview.setImageBitmap(bmp)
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
                if (results.isEmpty()) {
                    tvStatus.text = "No cities found for '$q'"
                } else {
                    tvStatus.text = "Tap a city to select it:"
                }
                lvResults.adapter = ArrayAdapter(
                    this@WidgetConfigActivity,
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

        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        setResult(Activity.RESULT_OK, result)
        finish()
    }
}
