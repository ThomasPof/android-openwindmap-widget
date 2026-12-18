package com.example.windwidget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.work.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

const val ACTION_REFRESH = "com.example.windwidget.ACTION_REFRESH"

fun widgetLayoutFor(context: Context, appWidgetId: Int): Int {
    val options = AppWidgetManager.getInstance(context).getAppWidgetOptions(appWidgetId)
    val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
    val columns = (minWidth + 30) / 70
    return if (minWidth == 0 || columns >= 4) {
        R.layout.widget_wind
    } else {
        R.layout.widget_wind_compact
    }
}

fun schedulePeriodicUpdate(
    context: Context,
    policy: ExistingPeriodicWorkPolicy = ExistingPeriodicWorkPolicy.KEEP
) {
    val periodic = PeriodicWorkRequestBuilder<WindUpdateWorker>(15, TimeUnit.MINUTES)
        .setConstraints(
            Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        )
        .setBackoffCriteria(
            BackoffPolicy.EXPONENTIAL,
            1,
            TimeUnit.MINUTES
        )
        .build()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(
        "openwindmap_periodic",
        policy,
        periodic
    )
}

class WindWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        installRefreshHandlers(context, appWidgetIds)
        schedulePeriodicUpdate(context)
    }

    override fun onEnabled(context: Context) {
        schedulePeriodicUpdate(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        installRefreshHandlers(context, intArrayOf(appWidgetId))
        triggerImmediateUpdate(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        appWidgetIds.forEach { WindWidgetPrefs.deleteConfig(context, it) }
    }

    override fun onDisabled(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork("openwindmap_periodic")
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) {
            triggerImmediateUpdate(context)
        }
    }

    private fun installRefreshHandlers(context: Context, appWidgetIds: IntArray) {
        val manager = AppWidgetManager.getInstance(context)
        for (appWidgetId in appWidgetIds) {
            val refreshIntent = Intent(context, WindWidgetProvider::class.java).apply {
                action = ACTION_REFRESH
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                appWidgetId,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val views = RemoteViews(context.packageName, widgetLayoutFor(context, appWidgetId))
            views.setOnClickPendingIntent(R.id.widget_root, pendingIntent)
            manager.partiallyUpdateAppWidget(appWidgetId, views)
        }
    }

    private fun triggerImmediateUpdate(context: Context) {
        showLoadingState(context)
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                performUpdate(context)
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun showLoadingState(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val component = ComponentName(context, WindWidgetProvider::class.java)
        val ids = manager.getAppWidgetIds(component)
        if (ids.isEmpty()) return

        for (id in ids) {
            val views = RemoteViews(context.packageName, widgetLayoutFor(context, id)).apply {
                setViewVisibility(R.id.pb_loading, android.view.View.VISIBLE)
                setViewVisibility(R.id.tv_updated, android.view.View.GONE)
            }
            manager.partiallyUpdateAppWidget(id, views)
        }
    }

    private fun performUpdate(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val component = ComponentName(context, WindWidgetProvider::class.java)
        val ids = manager.getAppWidgetIds(component)
        if (ids.isEmpty()) return

        try {
            for (appWidgetId in ids) {
                val stationId = WindWidgetPrefs.getStationId(context, appWidgetId)
                val useKnots = WindWidgetPrefs.isKnots(context, appWidgetId)
                val snapshot = OpenWindMapClient.fetchStationWithRetry(stationId, hoursBack = 4) ?: continue

                val avgVal = OpenWindMapClient.convertSpeed(snapshot.currentAvgKmh, useKnots).toInt()
                val maxVal = OpenWindMapClient.convertSpeed(snapshot.currentMaxKmh, useKnots).toInt()
                val unit = OpenWindMapClient.unitLabel(useKnots)

                val views = RemoteViews(context.packageName, widgetLayoutFor(context, appWidgetId)).apply {
                    setTextViewText(R.id.tv_station_name, snapshot.name)

                    val arrowBmp = WindChartRenderer.renderDirectionArrow(snapshot.currentHeading)
                    setImageViewBitmap(R.id.iv_current_dir_arrow, arrowBmp)

                    setTextViewText(R.id.tv_wind_avg, "$avgVal $unit")
                    setTextViewText(R.id.tv_wind_max, "Raf: $maxVal $unit")
                    setTextViewText(
                        R.id.tv_wind_dir,
                        "Dir: ${OpenWindMapClient.headingToCardinal(snapshot.currentHeading)}"
                    )
                    val timeStr = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
                    setTextViewText(R.id.tv_updated, timeStr)

                    // Masquer le spinner et réafficher l'heure mise à jour
                    setViewVisibility(R.id.pb_loading, android.view.View.GONE)
                    setViewVisibility(R.id.tv_updated, android.view.View.VISIBLE)

                    val chart = WindChartRenderer.render(snapshot.history, useKnots, snapshot.currentHeading)
                    setImageViewBitmap(R.id.iv_chart, chart)

                    val refreshIntent = Intent(context, WindWidgetProvider::class.java).apply {
                        action = ACTION_REFRESH
                    }
                    val pendingIntent = PendingIntent.getBroadcast(
                        context, appWidgetId, refreshIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    setOnClickPendingIntent(R.id.widget_root, pendingIntent)

                }

                manager.updateAppWidget(appWidgetId, views)
            }
        } finally {
            for (appWidgetId in ids) {
                val views = RemoteViews(context.packageName, widgetLayoutFor(context, appWidgetId)).apply {
                    setViewVisibility(R.id.pb_loading, android.view.View.GONE)
                    setViewVisibility(R.id.tv_updated, android.view.View.VISIBLE)
                }
                manager.partiallyUpdateAppWidget(appWidgetId, views)
            }
        }
    }

}

class WindUpdateWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val manager = AppWidgetManager.getInstance(applicationContext)
        val component = ComponentName(applicationContext, WindWidgetProvider::class.java)
        val ids = manager.getAppWidgetIds(component)

        for (appWidgetId in ids) {
            val views = RemoteViews(applicationContext.packageName, widgetLayoutFor(applicationContext, appWidgetId)).apply {
                setViewVisibility(R.id.pb_loading, android.view.View.VISIBLE)
                setViewVisibility(R.id.tv_updated, android.view.View.GONE)
            }
            manager.partiallyUpdateAppWidget(appWidgetId, views)
        }

        try {
            for (appWidgetId in ids) {
                val stationId = WindWidgetPrefs.getStationId(applicationContext, appWidgetId)
                val useKnots = WindWidgetPrefs.isKnots(applicationContext, appWidgetId)
                val snapshot = OpenWindMapClient.fetchStationWithRetry(stationId, hoursBack = 4) ?: continue

                val avgVal = OpenWindMapClient.convertSpeed(snapshot.currentAvgKmh, useKnots).toInt()
                val maxVal = OpenWindMapClient.convertSpeed(snapshot.currentMaxKmh, useKnots).toInt()
                val unit = OpenWindMapClient.unitLabel(useKnots)

                val views = RemoteViews(applicationContext.packageName, widgetLayoutFor(applicationContext, appWidgetId)).apply {
                    setTextViewText(R.id.tv_station_name, snapshot.name)

                    val arrowBmp = WindChartRenderer.renderDirectionArrow(snapshot.currentHeading)
                    setImageViewBitmap(R.id.iv_current_dir_arrow, arrowBmp)

                    setTextViewText(R.id.tv_wind_avg, "$avgVal $unit")
                    setTextViewText(R.id.tv_wind_max, "Raf: $maxVal $unit")
                    setTextViewText(
                        R.id.tv_wind_dir,
                        "Dir: ${OpenWindMapClient.headingToCardinal(snapshot.currentHeading)}"
                    )
                    val timeStr = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
                    setTextViewText(R.id.tv_updated, timeStr)

                    // Masquer le spinner et réafficher l'heure mise à jour
                    setViewVisibility(R.id.pb_loading, android.view.View.GONE)
                    setViewVisibility(R.id.tv_updated, android.view.View.VISIBLE)

                    val chart = WindChartRenderer.render(snapshot.history, useKnots, snapshot.currentHeading)
                    setImageViewBitmap(R.id.iv_chart, chart)

                    val refreshIntent = Intent(applicationContext, WindWidgetProvider::class.java).apply {
                        action = ACTION_REFRESH
                    }
                    val pendingIntent = PendingIntent.getBroadcast(
                        applicationContext, appWidgetId, refreshIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    setOnClickPendingIntent(R.id.widget_root, pendingIntent)

                }

                manager.updateAppWidget(appWidgetId, views)
            }
        } finally {
            // S'assurer de désactiver le spinner à la fin du traitement
            for (appWidgetId in ids) {
                val views = RemoteViews(applicationContext.packageName, widgetLayoutFor(applicationContext, appWidgetId)).apply {
                    setViewVisibility(R.id.pb_loading, android.view.View.GONE)
                    setViewVisibility(R.id.tv_updated, android.view.View.VISIBLE)
                }
                manager.partiallyUpdateAppWidget(appWidgetId, views)
            }
        }

        return Result.success()
    }
}
