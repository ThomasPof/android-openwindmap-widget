package com.example.windwidget

import android.Manifest
import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

const val EXTRA_EDIT_WIDGET_ID = "com.example.windwidget.EXTRA_EDIT_WIDGET_ID"

class WindWidgetConfigureActivity : AppCompatActivity() {

    private companion object {
        const val LOCATION_PERMISSION_REQUEST_CODE = 1001
    }

    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var nearbyStations = emptyList<NearbyStation>()
    private lateinit var nearbySpinner: Spinner
    private lateinit var nearbyAdapter: ArrayAdapter<String>
    private lateinit var searchRadiusField: EditText
    private val editingExistingWidget: Boolean
        get() = intent?.hasExtra(EXTRA_EDIT_WIDGET_ID) == true
    private var pendingLocationListener: LocationListener? = null
    private val configureScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        setContentView(R.layout.activity_wind_configure)

        val extras = intent?.extras
        appWidgetId = extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            extras.getInt(EXTRA_EDIT_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        val etStation = findViewById<EditText>(R.id.et_station_id)
        val rbKnots = findViewById<RadioButton>(R.id.rb_knots)
        val btnSave = findViewById<Button>(R.id.btn_save)
        nearbySpinner = findViewById(R.id.sp_nearby_stations)
        searchRadiusField = findViewById(R.id.et_search_radius)
        val nearbyStatus = findViewById<TextView>(R.id.tv_nearby_status)
        nearbyAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            mutableListOf("Sélectionnez une balise proche")
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        nearbySpinner.adapter = nearbyAdapter
        nearbySpinner.visibility = android.view.View.GONE
        if (editingExistingWidget) {
            etStation.setText(WindWidgetPrefs.getStationId(this, appWidgetId).toString())
            rbKnots.isChecked = WindWidgetPrefs.isKnots(this, appWidgetId)
            findViewById<RadioButton>(R.id.rb_kmh).isChecked = !rbKnots.isChecked
        }

        nearbySpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                val manualLabel = findViewById<TextView>(R.id.tv_manual_station_label)
                val useNearbyStation = position > 0
                manualLabel.visibility = if (useNearbyStation) android.view.View.GONE else android.view.View.VISIBLE
                etStation.visibility = if (useNearbyStation) android.view.View.GONE else android.view.View.VISIBLE
                if (useNearbyStation) etStation.text.clear()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        searchRadiusField.setOnEditorActionListener { _, _, _ ->
            loadNearbyStations(nearbyAdapter, nearbyStatus)
            true
        }

        btnSave.setOnClickListener {
            val manualIdText = etStation.text.toString().trim()
            val stationId = if (manualIdText.isNotEmpty()) {
                manualIdText.toIntOrNull()
            } else {
                nearbyStations.getOrNull(nearbySpinner.selectedItemPosition - 1)?.id
            }

            if (stationId == null || stationId <= 0) {
                Toast.makeText(
                    this,
                    "Sélectionnez une balise proche ou saisissez un ID valide",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }

            WindWidgetPrefs.saveConfig(this, appWidgetId, stationId, rbKnots.isChecked)

            val initialUpdate = OneTimeWorkRequestBuilder<WindUpdateWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(this).enqueue(initialUpdate)
            schedulePeriodicUpdate(this, ExistingPeriodicWorkPolicy.UPDATE)

            if (editingExistingWidget) {
                setResult(RESULT_CANCELED)
            } else {
                val resultValue = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                setResult(RESULT_OK, resultValue)
            }
            finish()
        }

        if (hasLocationPermission()) {
            loadNearbyStations(nearbyAdapter, nearbyStatus)
        } else {
            requestPermissions(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ),
                LOCATION_PERMISSION_REQUEST_CODE
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != LOCATION_PERMISSION_REQUEST_CODE) return

        val nearbyStatus = findViewById<TextView>(R.id.tv_nearby_status)
        if (hasLocationPermission()) {
            loadNearbyStations(nearbyAdapter, nearbyStatus)
        } else {
            nearbyStatus.text = "Localisation refusée. Vous pouvez saisir un ID manuellement."
        }
    }

    @SuppressLint("MissingPermission")
    private fun loadNearbyStations(
        adapter: ArrayAdapter<String>,
        statusView: TextView
    ) {
        nearbySpinner.visibility = android.view.View.GONE
        statusView.text = "Recherche de votre position..."
        val locationManager = getSystemService(LocationManager::class.java)
        val lastKnownLocation = getLastKnownLocation(locationManager)

        if (lastKnownLocation != null) {
            loadStationsFromLocation(lastKnownLocation, adapter, statusView)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val provider = when {
                locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ->
                    LocationManager.GPS_PROVIDER
                locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ->
                    LocationManager.NETWORK_PROVIDER
                else -> null
            }
            if (provider != null) {
                locationManager.getCurrentLocation(
                    provider,
                    CancellationSignal(),
                    mainExecutor
                ) { location ->
                    if (location != null) {
                        loadStationsFromLocation(location, adapter, statusView)
                    } else if (lastKnownLocation == null) {
                        loadStationsFromLocation(null, adapter, statusView)
                    }
                }
            } else if (lastKnownLocation == null) {
                requestLocationUpdate(locationManager, adapter, statusView)
            }
        } else if (lastKnownLocation == null) {
            requestLocationUpdate(locationManager, adapter, statusView)
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestLocationUpdate(
        locationManager: LocationManager,
        adapter: ArrayAdapter<String>,
        statusView: TextView
    ) {
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER
        ).filter { provider ->
            locationManager.isProviderEnabled(provider)
        }
        if (providers.isEmpty()) {
            loadStationsFromLocation(null, adapter, statusView)
            return
        }

        statusView.text = "Recherche de votre position..."
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                pendingLocationListener = null
                locationManager.removeUpdates(this)
                loadStationsFromLocation(location, adapter, statusView)
            }
        }
        pendingLocationListener = listener
        try {
            providers.forEach { provider ->
                locationManager.requestLocationUpdates(
                    provider,
                    1_000L,
                    0f,
                    listener,
                    Looper.getMainLooper()
                )
            }
            Handler(Looper.getMainLooper()).postDelayed({
                if (pendingLocationListener === listener) {
                    pendingLocationListener = null
                    locationManager.removeUpdates(listener)
                    loadStationsFromLocation(null, adapter, statusView)
                }
            }, 15_000L)
        } catch (_: SecurityException) {
            pendingLocationListener = null
            locationManager.removeUpdates(listener)
            loadStationsFromLocation(null, adapter, statusView)
        }
    }

    private fun loadStationsFromLocation(
        location: Location?,
        adapter: ArrayAdapter<String>,
        statusView: TextView
    ) {
        if (location == null) {
            nearbySpinner.visibility = android.view.View.GONE
            statusView.text = "Position indisponible. Vous pouvez saisir un ID manuellement."
            return
        }

        nearbySpinner.visibility = android.view.View.GONE
        statusView.text = "Chargement des balises proches..."
        val radiusKm = searchRadiusField.text.toString().toDoubleOrNull()
            ?.takeIf { it > 0.0 }
            ?: 30.0
        configureScope.launch {
            try {
                val stations = withContext(Dispatchers.IO) {
                    OpenWindMapClient.fetchNearbyStations(
                        location.latitude,
                        location.longitude,
                        radiusKm
                    )
                }
                nearbyStations = stations
                adapter.clear()
                adapter.add("Sélectionnez une balise proche")
                adapter.addAll(
                    stations.map { station ->
                        String.format(
                            Locale.getDefault(),
                            "%s — %.1f km (ID %d)",
                            station.name,
                            station.distanceKm,
                            station.id
                        )
                    }
                )
                adapter.notifyDataSetChanged()
                nearbySpinner.visibility = if (stations.isEmpty()) {
                    android.view.View.GONE
                } else {
                    android.view.View.VISIBLE
                }
                statusView.text = if (stations.isEmpty()) {
                    "Aucune balise dans un rayon de ${formatRadius(radiusKm)} km."
                } else {
                    "${stations.size} balise(s) trouvée(s), de la plus proche à la plus éloignée."
                }
            } catch (exception: Exception) {
                nearbySpinner.visibility = android.view.View.GONE
                statusView.text = "Impossible de charger les balises proches."
                exception.printStackTrace()
            }
        }
    }

    private fun formatRadius(radiusKm: Double): String =
        if (radiusKm % 1.0 == 0.0) radiusKm.toInt().toString()
        else String.format(Locale.getDefault(), "%.1f", radiusKm)

    private fun getLastKnownLocation(locationManager: LocationManager): Location? {
        if (!hasLocationPermission()) return null
        return try {
            locationManager.getProviders(true)
                .mapNotNull { provider -> locationManager.getLastKnownLocation(provider) }
                .maxByOrNull { location -> location.time }
        } catch (_: SecurityException) {
            null
        }
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED

    override fun onDestroy() {
        pendingLocationListener?.let { listener ->
            getSystemService(LocationManager::class.java).removeUpdates(listener)
        }
        configureScope.cancel()
        super.onDestroy()
    }
}
