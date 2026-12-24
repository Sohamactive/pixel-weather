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
        val appWidgetManager = AppWidgetManager.getInstance(applicationContext)

        if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            PixelWeatherWidgetProvider.refreshAndDrawWidget(applicationContext, appWidgetManager, widgetId, force)
        } else {
            val ids = appWidgetManager.getAppWidgetIds(
                ComponentName(applicationContext, PixelWeatherWidgetProvider::class.java)
            )
            for (id in ids) {
                PixelWeatherWidgetProvider.refreshAndDrawWidget(applicationContext, appWidgetManager, id, force)
            }
        }
        return Result.success()
    }

    companion object {
        const val KEY_WIDGET_ID = "widget_id"
        const val KEY_FORCE_REFRESH = "force_refresh"

        private fun periodicWorkName(widgetId: Int) = "pixel_weather_periodic_$widgetId"

        fun schedulePeriodicForWidget(context: Context, widgetId: Int) {
            val store = WidgetPrefsStore(context)
            val cfg = store.getWidgetConfig(widgetId)
            val wm = WorkManager.getInstance(context)
            val workName = periodicWorkName(widgetId)

            if (cfg.refreshMinutes <= 0) {
                wm.cancelUniqueWork(workName)
                return
            }

            val interval = cfg.refreshMinutes.coerceAtLeast(15).toLong()
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val req = PeriodicWorkRequestBuilder<WeatherUpdateWorker>(interval, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_WIDGET_ID to widgetId, KEY_FORCE_REFRESH to true))
                .build()

            wm.enqueueUniquePeriodicWork(workName, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        fun cancelForWidget(context: Context, widgetId: Int) {
            WorkManager.getInstance(context).cancelUniqueWork(periodicWorkName(widgetId))
        }

        fun enqueueImmediate(context: Context, widgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID) {
            val req = OneTimeWorkRequestBuilder<WeatherUpdateWorker>()
                .setInputData(workDataOf(KEY_WIDGET_ID to widgetId, KEY_FORCE_REFRESH to true))
                .build()
            WorkManager.getInstance(context).enqueue(req)
        }
    }
}
