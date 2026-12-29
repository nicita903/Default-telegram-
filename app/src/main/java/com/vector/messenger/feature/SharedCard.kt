package com.vector.messenger.feature

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import com.vector.messenger.telegram.request
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal sealed class SharedCard {
    class Person(val name: String, val number: String) : SharedCard()
    class Pin(val lat: Double, val lon: Double, val accuracy: Double) : SharedCard()
    fun payload() = when (this) {
        is Person -> request("inputMessageContact", "contact" to request("contact",
            "first_name" to name, "last_name" to "", "phone_number" to number, "user_id" to 0, "vcard" to ""))
        is Pin -> request("inputMessageLocation", "location" to request("location",
            "latitude" to lat, "longitude" to lon, "horizontal_accuracy" to (accuracy.takeIf { it in 0.0..1500.0 } ?: 0.0)))
    }
}

@SuppressLint("MissingPermission")
internal suspend fun currentPin(context: Context): SharedCard.Pin? = withTimeoutOrNull(15_000L) {
    val manager = context.getSystemService(LocationManager::class.java) ?: return@withTimeoutOrNull null
    val provider = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
        .firstOrNull { manager.isProviderEnabled(it) } ?: return@withTimeoutOrNull null
    suspendCancellableCoroutine<SharedCard.Pin> { cont ->
        val listener = object : LocationListener {
            override fun onLocationChanged(value: Location) {
                val age = SystemClock.elapsedRealtimeNanos() - value.elapsedRealtimeNanos
                if (!cont.isActive || age !in 0L..60_000_000_000L) return
                manager.removeUpdates(this)
                cont.resume(SharedCard.Pin(value.latitude, value.longitude, value.accuracy.toDouble()))
            }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Legacy callback")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        manager.requestLocationUpdates(provider, 1000L, 0f, listener, Looper.getMainLooper())
        cont.invokeOnCancellation { runCatching { manager.removeUpdates(listener) } }
    }
}
