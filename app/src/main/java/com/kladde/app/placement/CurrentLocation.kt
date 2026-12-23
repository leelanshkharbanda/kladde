package com.kladde.app.placement

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import com.kladde.app.entries.DraftPlace
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal sealed interface CurrentLocationResult {
    data class Found(
        val place: DraftPlace,
    ) : CurrentLocationResult

    data object PermissionRequested : CurrentLocationResult

    data object PermissionDenied : CurrentLocationResult

    data object ProviderUnavailable : CurrentLocationResult

    data object Failed : CurrentLocationResult
}

internal object CurrentLocationAccess {
    private const val TIMEOUT_MS = 10_000L

    fun hasForegroundPermission(context: Context): Boolean = hasFinePermission(context) || hasCoarsePermission(context)

    fun hasFinePermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun hasCoarsePermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    suspend fun readCurrent(context: Context): CurrentLocationResult {
        val fine = hasFinePermission(context)
        val coarse = hasCoarsePermission(context)
        if (!fine && !coarse) return CurrentLocationResult.PermissionDenied

        val manager =
            context.getSystemService(LocationManager::class.java)
                ?: return CurrentLocationResult.ProviderUnavailable
        val provider = selectProvider(manager, fine) ?: return CurrentLocationResult.ProviderUnavailable

        val location =
            withTimeoutOrNull(TIMEOUT_MS) {
                requestSingleFix(context, manager, provider)
            }
        if (!hasForegroundPermission(context) || (fine && !hasFinePermission(context))) {
            return CurrentLocationResult.PermissionDenied
        }
        if (location == null) return CurrentLocationResult.ProviderUnavailable
        val place =
            devicePlace(
                location.latitude,
                location.longitude,
                location.accuracy.takeIf { location.hasAccuracy() },
                fine,
            ) ?: return CurrentLocationResult.Failed
        return CurrentLocationResult.Found(place)
    }

    private fun selectProvider(
        manager: LocationManager,
        fine: Boolean,
    ): String? {
        val candidates =
            if (fine) {
                listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            } else {
                listOf(LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER)
            }
        return candidates.firstOrNull { provider ->
            try {
                manager.allProviders.contains(provider) && manager.isProviderEnabled(provider)
            } catch (_: Exception) {
                false
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestSingleFix(
        context: Context,
        manager: LocationManager,
        provider: String,
    ): Location? =
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            try {
                manager.getCurrentLocation(
                    provider,
                    signal,
                    ContextCompat.getMainExecutor(context),
                ) { location ->
                    if (continuation.isActive) continuation.resume(location)
                }
            } catch (_: SecurityException) {
                if (continuation.isActive) continuation.resume(null)
            } catch (_: IllegalArgumentException) {
                if (continuation.isActive) continuation.resume(null)
            }
        }
}
