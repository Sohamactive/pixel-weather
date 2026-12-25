package com.soham.pixelweather.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.work.*
import com.soham.pixelweather.data.WidgetPrefsStore
import java.util.concurrent.TimeUnit

class WeatherUpdateWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val widgetId = inputData.getInt(KEY_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val force = inputData.getBoolean(KEY_FORCE_REFRESH, true)
        val cacheOnly = inputData.getBoolean(KEY_CACHE_ONLY, false)
        val appWidgetManager = AppWidgetManager.getInstance(applicationContext)

        return try {
            if (cacheOnly) {
                if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    PixelWeatherWidgetProvider.drawCachedWidget(applicationContext, appWidgetManager, widgetId)
                } else {
                    PixelWeatherWidgetProvider.updateAllWidgetsFromCache(applicationContext)
                }
            } else if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                PixelWeatherWidgetProvider.refreshAndDrawWidget(applicationContext, appWidgetManager, widgetId, force)
            } else {
                val ids = appWidgetManager.getAppWidgetIds(
                    ComponentName(applicationContext, PixelWeatherWidgetProvider::class.java)
                )
                for (id in ids) {
                    PixelWeatherWidgetProvider.refreshAndDrawWidget(applicationContext, appWidgetManager, id, force)
                }
            }
            Result.success()
        } catch (_: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.success()
        }
    }

    companion object {
        const val KEY_WIDGET_ID = "widget_id"
        const val KEY_FORCE_REFRESH = "force_refresh"
        const val KEY_CACHE_ONLY = "cache_only"
        private const val SKY_TICK_WORK = "pixel_weather_sky_tick"

        private fun periodicWorkName(widgetId: Int) = "pixel_weather_periodic_$widgetId"
        private fun immediateWorkName(widgetId: Int) =
            if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) "pixel_weather_now_all"
            else "pixel_weather_now_$widgetId"

        fun schedulePeriodicForWidget(context: Context, widgetId: Int) {
            val store = WidgetPrefsStore(context)
            val cfg = store.getWidgetConfig(widgetId)
            val wm = WorkManager.getInstance(context)
            val workName = periodicWorkName(widgetId)

            if (cfg.refreshMinutes <= 0) {
                wm.cancelUniqueWork(workName)
            } else {
                val interval = cfg.refreshMinutes.coerceAtLeast(15).toLong()
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val req = PeriodicWorkRequestBuilder<WeatherUpdateWorker>(interval, TimeUnit.MINUTES)
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .setInputData(workDataOf(KEY_WIDGET_ID to widgetId, KEY_FORCE_REFRESH to true, KEY_CACHE_ONLY to false))
                    .build()
                wm.enqueueUniquePeriodicWork(workName, ExistingPeriodicWorkPolicy.UPDATE, req)
            }

            // Offline-safe sky/hour tick: redraw cached scenes as local time advances, no extra network.
            val skyReq = PeriodicWorkRequestBuilder<WeatherUpdateWorker>(15, TimeUnit.MINUTES)
                .setInputData(
                    workDataOf(
                        KEY_WIDGET_ID to AppWidgetManager.INVALID_APPWIDGET_ID,
                        KEY_FORCE_REFRESH to false,
                        KEY_CACHE_ONLY to true
                    )
                )
                .build()
            wm.enqueueUniquePeriodicWork(SKY_TICK_WORK, ExistingPeriodicWorkPolicy.KEEP, skyReq)
        }

        fun ensureScheduledForAll(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, PixelWeatherWidgetProvider::class.java))
            for (id in ids) schedulePeriodicForWidget(context, id)
        }

        fun cancelForWidget(context: Context, widgetId: Int) {
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork(periodicWorkName(widgetId))
            wm.cancelUniqueWork(immediateWorkName(widgetId))
        }

        fun cancelSkyTick(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(SKY_TICK_WORK)
        }

        fun enqueueImmediate(context: Context, widgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID) {
            val req = OneTimeWorkRequestBuilder<WeatherUpdateWorker>()
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .setInputData(workDataOf(KEY_WIDGET_ID to widgetId, KEY_FORCE_REFRESH to true, KEY_CACHE_ONLY to false))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                immediateWorkName(widgetId),
                ExistingWorkPolicy.REPLACE,
                req
            )
        }
    }
}
