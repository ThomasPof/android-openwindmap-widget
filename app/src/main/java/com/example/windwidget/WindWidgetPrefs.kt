package com.example.windwidget

import android.content.Context

object WindWidgetPrefs {
    private const val PREFS_NAME = "com.example.windwidget.prefs"
    private const val KEY_STATION_PREFIX = "station_id_"
    private const val KEY_KNOTS_PREFIX = "use_knots_"

    fun saveConfig(context: Context, appWidgetId: Int, stationId: Int, useKnots: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt(KEY_STATION_PREFIX + appWidgetId, stationId)
            .putBoolean(KEY_KNOTS_PREFIX + appWidgetId, useKnots)
            .apply()
    }

    fun getStationId(context: Context, appWidgetId: Int): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_STATION_PREFIX + appWidgetId, 110)
    }

    fun isKnots(context: Context, appWidgetId: Int): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_KNOTS_PREFIX + appWidgetId, true)
    }

    fun deleteConfig(context: Context, appWidgetId: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove(KEY_STATION_PREFIX + appWidgetId)
            .remove(KEY_KNOTS_PREFIX + appWidgetId)
            .apply()
    }
}
