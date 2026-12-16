package com.uberanalyzer.service

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.location.Location
import android.location.LocationManager
import android.os.Build

/** Process-local only. A stale or unavailable fix cannot authorize a swipe. */
internal object DirectionLocation {
    @Volatile private var latest: DirectionFix? = null
    @Volatile private var latestGps: DirectionFix? = null

    @Synchronized fun observe(location: Location) {
        if (!location.hasAccuracy() || location.isFromMockProvider) return
        val fix = DirectionFix(
            DirectionPoint(location.latitude, location.longitude),
            location.accuracy.toDouble(),
            location.elapsedRealtimeNanos / 1_000_000L
        )
        if (fix.capturedMs >= (latest?.capturedMs ?: 0L)) latest = fix
        if (location.provider == LocationManager.GPS_PROVIDER &&
            fix.capturedMs >= (latestGps?.capturedMs ?: 0L)) latestGps = fix
    }

    fun currentPreciseGps(context: Context, nowMs: Long): DirectionFix? {
        if (context.checkSelfPermission(ACCESS_FINE_LOCATION) != PERMISSION_GRANTED) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        if (!manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) return null
        return latestGps?.takeIf { nowMs - it.capturedMs in 0..10_000L &&
            it.accuracyMeters <= 100.0 && DirectionFilterPolicy.usable(it, nowMs) }
    }

    fun current(context: Context, nowMs: Long): DirectionFix? {
        if (context.checkSelfPermission(ACCESS_FINE_LOCATION) != PERMISSION_GRANTED &&
            context.checkSelfPermission(ACCESS_COARSE_LOCATION) != PERMISSION_GRANTED) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        val enabled = if (Build.VERSION.SDK_INT >= 28) manager.isLocationEnabled else
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER) || manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        return latest?.takeIf { enabled && DirectionFilterPolicy.usable(it, nowMs) }
    }
}
