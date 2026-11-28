package com.example.dogfriendlog.data

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
internal suspend fun oneLocation(context: Context, fine: Boolean): Location? = withTimeoutOrNull(10_000) {
    val manager = context.getSystemService(LocationManager::class.java)
    val providers = listOfNotNull(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER.takeIf { fine })
        .filter { manager.isProviderEnabled(it) }
    if (providers.isEmpty()) return@withTimeoutOrNull null
    suspendCancellableCoroutine { continuation ->
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                manager.removeUpdates(this)
                if (continuation.isActive) continuation.resume(location)
            }
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
            override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit
        }
        continuation.invokeOnCancellation { manager.removeUpdates(listener) }
        var started = false
        providers.forEach { provider ->
            if (runCatching { manager.requestSingleUpdate(provider, listener, Looper.getMainLooper()) }.isSuccess) started = true
        }
        if (!started && continuation.isActive) continuation.resume(null)
    }
}
