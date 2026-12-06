package com.example.util

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

data class ResolvedDeviceLocation(
    val exactLatitude: Double,
    val exactLongitude: Double,
    val coarseLatitude: Double,
    val coarseLongitude: Double,
    val isLiveGps: Boolean
)

object LocationAndGeoHelper {

    fun hasLocationPermission(context: Context): Boolean {
        val coarseGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val fineGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return coarseGranted || fineGranted
    }

    fun isLocationServicesEnabled(context: Context): Boolean {
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return false
        return runCatching { LocationManagerCompat.isLocationEnabled(manager) }.getOrDefault(false)
    }

    fun buildLocationSettingsIntent(): Intent {
        return Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
    }

    fun buildAppSettingsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        )
    }

    fun roundToCoarse(coordinate: Double): Double {
        return round(coordinate * 100.0) / 100.0
    }

    /**
     * Calculates geodesic WGS84 distance in kilometers using Android's Location.distanceBetween
     * API (Google Location Services standard), with a Haversine fallback for non-Android JVMs.
     */
    fun calculateDistanceKm(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double
    ): Double {
        return try {
            val results = FloatArray(1)
            Location.distanceBetween(lat1, lon1, lat2, lon2, results)
            val km = results[0].toDouble() / 1000.0
            if (km.isFinite() && km >= 0.0) km else haversineDistanceKm(lat1, lon1, lat2, lon2)
        } catch (_: Throwable) {
            haversineDistanceKm(lat1, lon1, lat2, lon2)
        }
    }

    fun haversineDistanceKm(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double
    ): Double {
        val earthRadiusKm = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2).pow(2)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return earthRadiusKm * c
    }

    fun formatDistanceLabel(distanceKm: Double): String {
        return when {
            distanceKm < 1.0 -> "< 1 km away"
            distanceKm < 10.0 -> String.format(Locale.US, "%.1f km away", distanceKm)
            else -> "${distanceKm.toInt()} km away"
        }
    }

    /**
     * Streams real-time device location updates from Google Play Services FusedLocationProviderClient.
     */
    @SuppressLint("MissingPermission")
    fun observeLocationUpdates(
        context: Context,
        intervalMs: Long = 15_000L,
        minDistanceMeters: Float = 100f
    ): Flow<ResolvedDeviceLocation> = callbackFlow {
        val appContext = context.applicationContext
        if (!hasLocationPermission(appContext)) {
            close()
            return@callbackFlow
        }

        val client = LocationServices.getFusedLocationProviderClient(appContext)
        val fineGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val priority = if (fineGranted) {
            Priority.PRIORITY_HIGH_ACCURACY
        } else {
            Priority.PRIORITY_BALANCED_POWER_ACCURACY
        }

        fun emitLocation(location: Location) {
            runCatching {
                trySend(
                    ResolvedDeviceLocation(
                        exactLatitude = location.latitude,
                        exactLongitude = location.longitude,
                        coarseLatitude = roundToCoarse(location.latitude),
                        coarseLongitude = roundToCoarse(location.longitude),
                        isLiveGps = true
                    )
                )
            }
        }

        runCatching {
            client.lastLocation.addOnSuccessListener { last ->
                if (last != null) {
                    emitLocation(last)
                }
            }
        }

        val request = LocationRequest.Builder(priority, intervalMs)
            .setMinUpdateIntervalMillis(5_000L)
            .setMinUpdateDistanceMeters(minDistanceMeters)
            .build()

        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val latest = result.lastLocation ?: return
                emitLocation(latest)
            }
        }

        val started = runCatching {
            client.requestLocationUpdates(request, callback, Looper.getMainLooper())
            true
        }.getOrDefault(false)

        if (!started) {
            close()
            return@callbackFlow
        }

        awaitClose {
            runCatching { client.removeLocationUpdates(callback) }
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun fetchCurrentLocation(context: Context): ResolvedDeviceLocation? {
        if (!hasLocationPermission(context)) return null
        val client = runCatching {
            LocationServices.getFusedLocationProviderClient(context.applicationContext)
        }.getOrNull() ?: return null
        val fineGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val priority = if (fineGranted) {
            Priority.PRIORITY_HIGH_ACCURACY
        } else {
            Priority.PRIORITY_BALANCED_POWER_ACCURACY
        }

        val currentLocation: Location? = suspendCancellableCoroutine { cont ->
            val cts = CancellationTokenSource()
            cont.invokeOnCancellation { cts.cancel() }
            try {
                client.getCurrentLocation(priority, cts.token)
                    .addOnSuccessListener { loc ->
                        if (loc != null) {
                            cont.resume(loc)
                        } else {
                            runCatching {
                                client.lastLocation
                                    .addOnSuccessListener { last -> cont.resume(last) }
                                    .addOnFailureListener { cont.resume(null) }
                            }.onFailure { cont.resume(null) }
                        }
                    }
                    .addOnFailureListener {
                        runCatching {
                            client.lastLocation
                                .addOnSuccessListener { last -> cont.resume(last) }
                                .addOnFailureListener { cont.resume(null) }
                        }.onFailure { cont.resume(null) }
                    }
            } catch (_: Throwable) {
                if (cont.isActive) cont.resume(null)
            }
        }

        val location = currentLocation ?: return null
        return ResolvedDeviceLocation(
            exactLatitude = location.latitude,
            exactLongitude = location.longitude,
            coarseLatitude = roundToCoarse(location.latitude),
            coarseLongitude = roundToCoarse(location.longitude),
            isLiveGps = true
        )
    }
}
