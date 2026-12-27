package com.sooraj.facefinder

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

enum class PhotoAccess { NONE, PARTIAL, FULL }

data class PermState(
    val photos: PhotoAccess = PhotoAccess.NONE,
    val notifications: Boolean = false,
    val allFiles: Boolean = false,
    val battery: Boolean = false,
) {
    val required: Boolean get() = photos != PhotoAccess.NONE && notifications
}

fun readPerms(ctx: Context): PermState {
    fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    val photos = when {
        Build.VERSION.SDK_INT >= 33 && granted(Manifest.permission.READ_MEDIA_IMAGES) -> PhotoAccess.FULL
        Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> PhotoAccess.PARTIAL
        Build.VERSION.SDK_INT < 33 && granted(Manifest.permission.READ_EXTERNAL_STORAGE) -> PhotoAccess.FULL
        Environment.isExternalStorageManager() -> PhotoAccess.FULL
        else -> PhotoAccess.NONE
    }
    val pm = ctx.getSystemService(PowerManager::class.java)
    return PermState(
        photos = photos,
        notifications = NotificationManagerCompat.from(ctx).areNotificationsEnabled(),
        allFiles = Environment.isExternalStorageManager(),
        battery = pm.isIgnoringBatteryOptimizations(ctx.packageName),
    )
}

fun photoPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private fun Context.tryStart(intent: Intent): Boolean = try {
    startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (e: Exception) {
    false
}

fun openAppDetails(ctx: Context) {
    ctx.tryStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
}

fun openAllFilesAccess(ctx: Context) {
    val ok = ctx.tryStart(
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", ctx.packageName, null))
    ) || ctx.tryStart(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
    if (!ok) openAppDetails(ctx)
}

@Suppress("BatteryLife")
fun openBatteryExemption(ctx: Context) {
    val ok = ctx.tryStart(
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
    ) || ctx.tryStart(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    if (!ok) openAppDetails(ctx)
}

/**
 * iQOO / vivo (Funtouch OS) kill background apps on their own schedule, on top of Android's rules.
 * There is no public API for their switches, so this tries the known vivo settings screens and falls
 * back to the app's info page. Screen names change between Funtouch versions.
 */
fun openOemBackgroundSettings(ctx: Context) {
    val candidates = listOf(
        ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
        ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
        ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
        ComponentName("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"),
    )
    for (c in candidates) {
        if (ctx.tryStart(Intent().setComponent(c))) return
    }
    openAppDetails(ctx)
}

val isVivoFamily: Boolean
    get() = Build.MANUFACTURER.lowercase().let { it.contains("vivo") || it.contains("iqoo") }
