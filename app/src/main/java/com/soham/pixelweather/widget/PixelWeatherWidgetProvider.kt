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
import android.view.View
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
                val owned = mgr.getAppWidgetIds(ComponentName(context, PixelWeatherWidgetProvider::class.java))
                if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID && owned.contains(widgetId)) {
                    val pendingResult = goAsync()
                    CoroutineScope(Dispatchers.IO).launch {
                        try {
                            drawCachedWidget(context, mgr, widgetId, isSyncing = true)
                            refreshAndDrawWidget(context, mgr, widgetId, forceRefresh = true)
                        } catch (_: Exception) {
                            drawCachedWidget(context, mgr, widgetId, isSyncing = false)
                        } finally {
                            pendingResult.finish()
                        }
                    }
                }
            }
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> {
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
        val remaining = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, PixelWeatherWidgetProvider::class.java))
        if (remaining.isEmpty()) WeatherUpdateWorker.cancelSkyTick(context)
    }

    companion object {
        const val ACTION_REFRESH_WIDGET = "com.soham.pixelweather.ACTION_REFRESH_WIDGET"
        private val FRAME_IDS = intArrayOf(
            R.id.widget_frame_0,
            R.id.widget_frame_1,
            R.id.widget_frame_2,
            R.id.widget_frame_3,
            R.id.widget_frame_4,
            R.id.widget_frame_5,
            R.id.widget_frame_6,
            R.id.widget_frame_7,
            R.id.widget_frame_8,
            R.id.widget_frame_9,
            R.id.widget_frame_10,
            R.id.widget_frame_11
        )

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

        /** Immediately redraws all placed widgets from cache (e.g., after any in-app change). */
        fun updateAllWidgetsFromCache(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, PixelWeatherWidgetProvider::class.java))
            for (id in ids) {
                drawCachedWidget(context, mgr, id, isSyncing = false)
            }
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
            isSyncing: Boolean,
            allowAnimation: Boolean
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_pixel_weather)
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

            if (allowAnimation && cfg.animatedWidget) {
                val frames = PixelWeatherRenderer.renderAnimatedWidgetFrames(
                    forecast = forecast,
                    config = cfg,
                    widthDp = widthDp,
                    heightDp = heightDp,
                    density = density,
                    isSyncing = isSyncing
                )
                views.setViewVisibility(R.id.widget_flipper, View.VISIBLE)
                views.setViewVisibility(R.id.widget_image, View.GONE)
                for (i in FRAME_IDS.indices) {
                    views.setImageViewBitmap(FRAME_IDS[i], frames[i])
                    views.setOnClickPendingIntent(FRAME_IDS[i], openPi)
                }
                views.setOnClickPendingIntent(R.id.widget_flipper, openPi)
            } else {
                val bitmap = PixelWeatherRenderer.renderWidgetBitmap(
                    forecast = forecast,
                    config = cfg,
                    widthDp = widthDp,
                    heightDp = heightDp,
                    density = density,
                    isSyncing = isSyncing,
                    forAnimation = false
                )
                views.setViewVisibility(R.id.widget_flipper, View.GONE)
                views.setViewVisibility(R.id.widget_image, View.VISIBLE)
                views.setImageViewBitmap(R.id.widget_image, bitmap)
                views.setOnClickPendingIntent(R.id.widget_image, openPi)
            }

            views.setViewVisibility(R.id.widget_refresh_btn, View.GONE)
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

            // Try animated (or static) exact-size push; fall back cleanly to single static frame if Binder rejects!
            try {
                if (!cfg.animatedWidget && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    @Suppress("DEPRECATION")
                    val sizes = opts.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
                    if (!sizes.isNullOrEmpty()) {
                        val map = LinkedHashMap<SizeF, RemoteViews>()
                        for (sz in sizes.take(3)) {
                            val w = sz.width.roundToInt().coerceIn(110, 560)
                            val h = sz.height.roundToInt().coerceIn(100, 560)
                            map[sz] = buildSingleRemoteViews(context, widgetId, cfg, forecast, w, h, density, isSyncing, allowAnimation = false)
                        }
                        mgr.updateAppWidget(widgetId, RemoteViews(map))
                        return
                    }
                }

                // For animated 12-frame ViewFlipper, send exact current orientation size so RGB_565 payload stays < 1.05 MB.
                val (wDp, hDp) = getWidgetSizeDp(context, opts)
                val views = buildSingleRemoteViews(context, widgetId, cfg, forecast, wDp, hDp, density, isSyncing, allowAnimation = cfg.animatedWidget)
                mgr.updateAppWidget(widgetId, views)
            } catch (_: Exception) {
                // Safe single-frame static fallback
                val (wDp, hDp) = getWidgetSizeDp(context, opts)
                val fallback = buildSingleRemoteViews(context, widgetId, cfg, forecast, wDp, hDp, density, isSyncing, allowAnimation = false)
                mgr.updateAppWidget(widgetId, fallback)
            }
        }
    }
}
