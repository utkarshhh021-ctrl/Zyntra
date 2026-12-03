package com.zyntra.mesh.hardware

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Bundle
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class OfflineFix(
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double = 0.0,
    val accuracyMeters: Float = 0f,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Pure offline satellite GPS provider using Android LocationManager.GPS_PROVIDER
 * and live BatteryManager telemetry (zero network / zero Google Play Services).
 */
class OfflineGpsProvider(private val context: Context) {

    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager

    private val _lastFix = MutableStateFlow<OfflineFix?>(null)
    val lastFix: StateFlow<OfflineFix?> = _lastFix.asStateFlow()

    private val _gpsActive = MutableStateFlow(false)
    val gpsActive: StateFlow<Boolean> = _gpsActive.asStateFlow()

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            _lastFix.value = OfflineFix(
                latitude = location.latitude,
                longitude = location.longitude,
                altitudeMeters = location.altitude,
                accuracyMeters = location.accuracy,
                timestampMs = location.time.takeIf { it > 0L } ?: System.currentTimeMillis()
            )
        }

        @Deprecated("Deprecated in API 29")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    @SuppressLint("MissingPermission")
    fun startGpsUpdates() {
        val lm = locationManager ?: return
        runCatching {
            val cached = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
            if (cached != null && _lastFix.value == null) {
                _lastFix.value = OfflineFix(
                    latitude = cached.latitude,
                    longitude = cached.longitude,
                    altitudeMeters = cached.altitude,
                    accuracyMeters = cached.accuracy,
                    timestampMs = cached.time
                )
            }
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    4_000L,
                    2f,
                    listener,
                    Looper.getMainLooper()
                )
                _gpsActive.value = true
            }
        }
    }

    fun stopGpsUpdates() {
        runCatching { locationManager?.removeUpdates(listener) }
        _gpsActive.value = false
    }

    @SuppressLint("MissingPermission")
    fun currentFixOrLastKnown(): OfflineFix? {
        _lastFix.value?.let { return it }
        val lm = locationManager ?: return null
        val cached = runCatching {
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
        }.getOrNull() ?: return null
        return OfflineFix(
            latitude = cached.latitude,
            longitude = cached.longitude,
            altitudeMeters = cached.altitude,
            accuracyMeters = cached.accuracy,
            timestampMs = cached.time
        ).also { _lastFix.value = it }
    }

    fun batteryPercentage(): Int {
        val pct = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100
        return if (pct in 0..100) pct else 100
    }

    companion object {
        private const val EARTH_RADIUS_M = 6_371_000.0

        /**
         * Returns Haversine ground distance in meters between two WGS-84 coordinates.
         */
        fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
                sin(dLon / 2) * sin(dLon / 2)
            val c = 2 * atan2(sqrt(a), sqrt(1 - a))
            return EARTH_RADIUS_M * c
        }

        /**
         * Returns initial compass bearing in degrees [0, 360) from point 1 to point 2.
         */
        fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
            val phi1 = Math.toRadians(lat1)
            val phi2 = Math.toRadians(lat2)
            val dLon = Math.toRadians(lon2 - lon1)
            val y = sin(dLon) * cos(phi2)
            val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
            val theta = Math.toDegrees(atan2(y, x))
            return ((theta + 360.0) % 360.0).toFloat()
        }
    }
}
