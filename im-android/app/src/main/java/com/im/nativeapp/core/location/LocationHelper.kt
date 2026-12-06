package com.im.nativeapp.core.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** WGS-84 坐标（后端按原样存，不做坐标系转换） */
data class LatLng(val lat: Double, val lng: Double)

/**
 * 一次性定位。
 *
 * 交友只需要「用户点更新位置时的一个点 + 7 天有效」，所以不做后台定位、不引 Google 服务：
 * 优先用 LocationManager 的最近已知位置（GPS/NETWORK/PASSIVE 里取最新的一个）；
 * Android 12+ 再尝试一次 getCurrentLocation 拿更实时的点（失败仍然回落）。
 */
@Singleton
class LocationHelper @Inject constructor(
    @ApplicationContext private val context: Context
) {
    fun hasPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    /** 同步取最近一次已知位置；拿不到返回 null（完全正常的状态，不要报错） */
    fun lastKnown(): LatLng? {
        if (!hasPermission()) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val candidates = runCatching { lm.getProviders(true) }.getOrNull().orEmpty()
            .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
        val best = candidates.maxByOrNull { it.time } ?: return null
        return LatLng(best.latitude, best.longitude)
    }

    /**
     * 取当前位置：优先 getCurrentLocation（Android 12+，带超时兜底），
     * 不可用时立即回落 lastKnown()。回调在主线程。
     */
    fun current(onResult: (LatLng?) -> Unit) {
        val fallback = { onResult(lastKnown()) }
        if (!hasPermission()) {
            onResult(null)
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            fallback()
            return
        }
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (lm == null) {
            fallback()
            return
        }
        val provider = when {
            runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false) ->
                LocationManager.GPS_PROVIDER
            runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false) ->
                LocationManager.NETWORK_PROVIDER
            else -> null
        }
        if (provider == null) {
            fallback()
            return
        }
        runCatching {
            lm.getCurrentLocation(provider, null, context.mainExecutor) { loc ->
                if (loc != null) onResult(LatLng(loc.latitude, loc.longitude)) else fallback()
            }
        }.onFailure { fallback() }
    }
}
