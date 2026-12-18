package com.example.windwidget

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.time.Instant
import java.time.temporal.ChronoUnit

data class WindSample(
    val timestamp: Instant,
    val avgKmh: Float,
    val maxKmh: Float,
    val headingDeg: Float
)

data class StationSnapshot(
    val name: String,
    val currentAvgKmh: Float,
    val currentMaxKmh: Float,
    val currentHeading: Float,
    val history: List<WindSample>
)

data class NearbyStation(
    val id: Int,
    val name: String,
    val distanceKm: Double
)

object OpenWindMapClient {
    private val client = OkHttpClient()

    fun fetchNearbyStations(
        latitude: Double,
        longitude: Double,
        radiusKm: Double = 30.0
    ): List<NearbyStation> {
        val request = Request.Builder()
            .url("https://api.openwindmap.org/v1/live/all")
            .build()
        val json = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                error("Live API HTTP ${response.code}")
            }
            JSONObject(response.body?.string() ?: error("Live API returned an empty response"))
        }

        val stations = json.optJSONArray("data") ?: return emptyList()
        return buildList {
            for (index in 0 until stations.length()) {
                val station = stations.optJSONObject(index) ?: continue
                val location = station.optJSONObject("location") ?: continue
                val stationId = station.optInt("id", -1)
                val stationLatitude = location.optDouble("latitude", Double.NaN)
                val stationLongitude = location.optDouble("longitude", Double.NaN)
                if (stationId <= 0 || !stationLatitude.isFinite() || !stationLongitude.isFinite()) {
                    continue
                }

                val distanceKm = distanceKm(
                    latitude,
                    longitude,
                    stationLatitude,
                    stationLongitude
                )
                if (distanceKm <= radiusKm) {
                    add(
                        NearbyStation(
                            id = stationId,
                            name = station.optJSONObject("meta")
                                ?.optString("name")
                                ?.takeIf { it.isNotBlank() }
                                ?: "Balise $stationId",
                            distanceKm = distanceKm
                        )
                    )
                }
            }
        }.sortedBy { it.distanceKm }
    }

    private fun distanceKm(
        latitude1: Double,
        longitude1: Double,
        latitude2: Double,
        longitude2: Double
    ): Double {
        val earthRadiusKm = 6371.0
        val latitudeDelta = Math.toRadians(latitude2 - latitude1)
        val longitudeDelta = Math.toRadians(longitude2 - longitude1)
        val a = kotlin.math.sin(latitudeDelta / 2).let { it * it } +
            kotlin.math.cos(Math.toRadians(latitude1)) *
            kotlin.math.cos(Math.toRadians(latitude2)) *
            kotlin.math.sin(longitudeDelta / 2).let { it * it }
        return 2 * earthRadiusKm * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))
    }

    fun fetchStation(stationId: Int, hoursBack: Long = 4): StationSnapshot? {
        return try {
            val liveReq = Request.Builder()
                .url("https://api.openwindmap.org/v1/live/$stationId")
                .build()
            val liveJson = client.newCall(liveReq).execute().use { resp ->
                if (!resp.isSuccessful) return null
                JSONObject(resp.body?.string() ?: return null)
            }
            val data = liveJson.getJSONObject("data")
            val name = data.getJSONObject("meta").optString("name", "Balise $stationId")
            val meas = data.getJSONObject("measurements")
            val avg = meas.optDouble("wind_speed_avg", 0.0).toFloat()
            val max = meas.optDouble("wind_speed_max", 0.0).toFloat()
            val heading = meas.optDouble("wind_heading", 0.0).toFloat()

            val archReq = Request.Builder()
                .url("https://api.openwindmap.org/v1/archive/$stationId?start=last-day&stop=now&format=json")
                .build()
            val samples = mutableListOf<WindSample>()
            val cutoff = Instant.now().minus(hoursBack, ChronoUnit.HOURS)

            client.newCall(archReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val archJson = JSONObject(resp.body?.string() ?: "{}")
                    val rows = archJson.optJSONArray("data")
                    if (rows != null) {
                        for (i in 0 until rows.length()) {
                            val row = rows.getJSONArray(i)
                            val timeStr = row.optString(0)
                            val ts = runCatching { Instant.parse(timeStr) }.getOrNull() ?: continue
                            if (ts.isBefore(cutoff)) continue

                            samples.add(
                                WindSample(
                                    timestamp = ts,
                                    avgKmh = row.optDouble(4, 0.0).toFloat(),
                                    maxKmh = row.optDouble(5, 0.0).toFloat(),
                                    headingDeg = row.optDouble(6, 0.0).toFloat()
                                )
                            )
                        }
                    }
                }
            }

            StationSnapshot(name, avg, max, heading, samples)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun fetchStationWithRetry(stationId: Int, hoursBack: Long = 4, retries: Int = 3): StationSnapshot? {
        for (attempt in 0 until retries) {
            val result = fetchStation(stationId, hoursBack)
            if (result != null) return result
            if (attempt < retries - 1) {
                try {
                    Thread.sleep(1500)
                } catch (ignored: InterruptedException) {
                }
            }
        }
        return null
    }

    fun convertSpeed(kmh: Float, useKnots: Boolean): Float =
        if (useKnots) kmh * 0.539957f else kmh

    fun unitLabel(useKnots: Boolean): String = if (useKnots) "kt" else "km/h"

    fun headingToCardinal(deg: Float): String {
        val dirs = arrayOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")
        val idx = ((deg + 22.5f) % 360f / 45f).toInt().coerceIn(0, 7)
        return "${dirs[idx]} (${deg.toInt()}°)"
    }
}
