package com.soham.pixelweather.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.widget.RemoteViews
import com.soham.pixelweather.R
import com.soham.pixelweather.data.WeatherForecast
import com.soham.pixelweather.data.WeatherRepository
import com.soham.pixelweather.data.WidgetConfig
import com.soham.pixelweather.data.WidgetPrefsStore
import com.soham.pixelweather.engine.PixelWeatherRenderer
import com.soham.pixelweather.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class PixelWeatherWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        val mgr = AppWidgetManager.getInstance(context)
        when (action) {
            ACTION_REFRESH_WIDGET -> {
                val widgetId = intent.getIntExtra(
                    AppWidgetManager.EXTRA_APPWIDGET_ID,
                    AppWidgetManager.INVALID_APPWIDGET_ID
                )
                if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    val pendingResult = goAsync()
                    CoroutineScope(Dispatchers.IO).launch {
                        try {
                            drawCachedWidget(context, mgr, widgetId, isSyncing = true)
                            refreshAndDrawWidget(context, mgr, widgetId, forceRefresh = true)
                        } finally {
                            pendingResult.finish()
                        }
                    }
                }
            }
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                val ids = mgr.getAppWidgetIds(ComponentName(context, PixelWeatherWidgetProvider::class.java))
                for (id in ids) {
                    drawCachedWidget(context, mgr, id, isSyncing = false)
                    WeatherUpdateWorker.schedulePeriodicForWidget(context, id)
                }
                if (ids.isNotEmpty()) WeatherUpdateWorker.enqueueImmediate(context)
            }
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            drawCachedWidget(context, appWidgetManager, id, isSyncing = false)
            WeatherUpdateWorker.schedulePeriodicForWidget(context, id)
            WeatherUpdateWorker.enqueueImmediate(context, id)
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        drawCachedWidget(context, appWidgetManager, appWidgetId, isSyncing = false, optionsOverride = newOptions)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        val store = WidgetPrefsStore(context)
        for (id in appWidgetIds) {
            store.deleteWidgetConfig(id)
            WeatherUpdateWorker.cancelForWidget(context, id)
        }
    }

    companion object {
        const val ACTION_REFRESH_WIDGET = "com.soham.pixelweather.ACTION_REFRESH_WIDGET"

        /**
         * Reads Android's true orientation-specific widget dimensions:
         * - Portrait: OPTION_APPWIDGET_MIN_WIDTH x OPTION_APPWIDGET_MAX_HEIGHT
         * - Landscape: OPTION_APPWIDGET_MAX_WIDTH x OPTION_APPWIDGET_MIN_HEIGHT
         */
        fun getWidgetSizeDp(context: Context, opts: Bundle): Pair<Int, Int> {
            val isLandscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val minW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
            val maxW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
            val minH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
            val maxH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)

            val rawW = if (isLandscape) (if (maxW > 0) maxW else minW) else (if (minW > 0) minW else maxW)
            val rawH = if (isLandscape) (if (minH > 0) minH else maxH) else (if (maxH > 0) maxH else minH)

            val w = (if (rawW > 0) rawW else 300).coerceIn(110, 560)
            val h = (if (rawH > 0) rawH else 155).coerceIn(100, 560)
            return w to h
        }

        fun drawCachedWidget(
            context: Context,
            mgr: AppWidgetManager,
            widgetId: Int,
            isSyncing: Boolean = false,
            optionsOverride: Bundle? = null
        ) {
            val store = WidgetPrefsStore(context)
            val repo = WeatherRepository(context)
            val cfg = store.getWidgetConfig(widgetId)
            val city = store.getCity(cfg.cityId)
            val fc = repo.getCachedForecast(city.id) ?: WeatherRepository.fallbackForecast(city)
            pushRemoteViews(context, mgr, widgetId, fc, isSyncing, optionsOverride)
        }

        suspend fun refreshAndDrawWidget(
            context: Context,
            mgr: AppWidgetManager,
            widgetId: Int,
            forceRefresh: Boolean = true
        ) {
            val store = WidgetPrefsStore(context)
            val repo = WeatherRepository(context)
            val cfg = store.getWidgetConfig(widgetId)
            val fc = repo.fetchForecastForCity(cfg.cityId, forceRefresh = forceRefresh)
            pushRemoteViews(context, mgr, widgetId, fc, isSyncing = false)
        }

        private fun buildSingleRemoteViews(
            context: Context,
            widgetId: Int,
            cfg: WidgetConfig,
            forecast: WeatherForecast,
            widthDp: Int,
            heightDp: Int,
            density: Float,
            isSyncing: Boolean
        ): RemoteViews {
            val bitmap = PixelWeatherRenderer.renderWidgetBitmap(
                forecast = forecast,
                config = cfg,
                widthDp = widthDp,
                heightDp = heightDp,
                density = density,
                isSyncing = isSyncing
            )

            val views = RemoteViews(context.packageName, R.layout.widget_pixel_weather)
            views.setImageViewBitmap(R.id.widget_image, bitmap)

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(MainActivity.EXTRA_CITY_ID, cfg.cityId)
            }
            val openPi = PendingIntent.getActivity(
                context,
                widgetId * 2,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_image, openPi)

            val refreshIntent = Intent(context, PixelWeatherWidgetProvider::class.java).apply {
                action = ACTION_REFRESH_WIDGET
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
            }
            val refreshPi = PendingIntent.getBroadcast(
                context,
                widgetId * 2 + 1,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_refresh_btn, refreshPi)
            return views
        }

        fun pushRemoteViews(
            context: Context,
            mgr: AppWidgetManager,
            widgetId: Int,
            forecast: WeatherForecast,
            isSyncing: Boolean,
            optionsOverride: Bundle? = null
        ) {
            val store = WidgetPrefsStore(context)
            val cfg = store.getWidgetConfig(widgetId)
            val opts = optionsOverride ?: mgr.getAppWidgetOptions(widgetId)
            val density = context.resources.displayMetrics.density.coerceIn(1.5f, 3.0f)

            // Android 12+ (API 31+): provide exact per-SizeF RemoteViews map so launcher never scales or crops
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                @Suppress("DEPRECATION")
                val sizes = opts.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
                if (!sizes.isNullOrEmpty()) {
                    val map = LinkedHashMap<SizeF, RemoteViews>()
                    for (sz in sizes.take(4)) {
                        val w = sz.width.roundToInt().coerceIn(110, 560)
                        val h = sz.height.roundToInt().coerceIn(100, 560)
                        map[sz] = buildSingleRemoteViews(context, widgetId, cfg, forecast, w, h, density, isSyncing)
                    }
                    mgr.updateAppWidget(widgetId, RemoteViews(map))
                    return
                }
            }

            val (wDp, hDp) = getWidgetSizeDp(context, opts)
            val views = buildSingleRemoteViews(context, widgetId, cfg, forecast, wDp, hDp, density, isSyncing)
            mgr.updateAppWidget(widgetId, views)
        }
    }
}
