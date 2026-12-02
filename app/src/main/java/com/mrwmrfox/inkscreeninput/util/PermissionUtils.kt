package com.mrwmrfox.inkscreeninput.util

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * 权限与系统开关判断。
 *
 * Android 12（API 31）及以上：
 *   BLUETOOTH_SCAN（manifest 里声明 neverForLocation）、BLUETOOTH_CONNECT、CAMERA
 * Android 11（API 30）及以下：
 *   BLUETOOTH / BLUETOOTH_ADMIN（普通权限，安装即授予）、ACCESS_FINE_LOCATION（运行时）
 *   并且旧系统上 BLE 扫描依赖「定位服务」处于开启状态，否则扫不到任何设备
 */
object PermissionUtils {

    fun bleRuntimePermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun hasBlePermissions(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            isGranted(context, Manifest.permission.BLUETOOTH_SCAN) &&
                isGranted(context, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            isGranted(context, Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun hasCameraPermission(context: Context): Boolean =
        isGranted(context, Manifest.permission.CAMERA)

    fun isGranted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** 只有 Android 11 及以下才需要关心定位服务开关 */
    fun needsLocationForScan(): Boolean = Build.VERSION.SDK_INT <= Build.VERSION_CODES.R

    fun isLocationServiceEnabled(context: Context): Boolean {
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                manager.isLocationEnabled
            } else {
                manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                    manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            }
        } catch (e: Exception) {
            true
        }
    }
}
