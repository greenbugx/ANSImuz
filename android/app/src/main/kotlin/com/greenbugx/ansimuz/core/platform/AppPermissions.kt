package com.greenbugx.ansimuz.core.platform

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

internal data class AppPermissionSnapshot(
    val requiresNotificationPermission: Boolean,
    val notificationsGranted: Boolean,
    val requiresBatteryExemption: Boolean,
    val batteryOptimizationIgnored: Boolean,
) {
    val allGranted: Boolean
        get() =
            (!requiresNotificationPermission || notificationsGranted) &&
                (!requiresBatteryExemption || batteryOptimizationIgnored)
}

internal object AppPermissions {
    private const val PREFS_NAME = "ansimuz_ui_prefs"
    private const val KEY_PERMISSIONS_ONBOARDING_DONE = "permissions_onboarding_done"

    fun snapshot(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): AppPermissionSnapshot {
        val requiresNotifications = sdkInt >= Build.VERSION_CODES.TIRAMISU
        val notificationsGranted =
            if (!requiresNotifications) {
                true
            } else {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
            }

        val requiresBattery = sdkInt >= Build.VERSION_CODES.M
        val batteryIgnored =
            if (!requiresBattery) {
                true
            } else {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true
            }

        return AppPermissionSnapshot(
            requiresNotificationPermission = requiresNotifications,
            notificationsGranted = notificationsGranted,
            requiresBatteryExemption = requiresBattery,
            batteryOptimizationIgnored = batteryIgnored,
        )
    }

    fun shouldShowOnboardingPrompt(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): Boolean {
        if (hasCompletedOnboarding(context)) return false
        val snap = snapshot(context, sdkInt)
        if (snap.allGranted) {
            markOnboardingCompleted(context)
            return false
        }
        return true
    }

    fun hasCompletedOnboarding(context: Context): Boolean =
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_PERMISSIONS_ONBOARDING_DONE, false)

    fun markOnboardingCompleted(context: Context) {
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PERMISSIONS_ONBOARDING_DONE, true)
            .apply()
    }

    @SuppressLint("BatteryLife")
    fun batteryOptimizationIntents(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): List<Intent> {
        val packageUri = Uri.fromParts("package", context.packageName, null)
        return buildList {
            if (sdkInt >= Build.VERSION_CODES.M) {
                add(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = packageUri
                    },
                )
                add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
            add(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = packageUri
                },
            )
        }
    }

    fun notificationSettingsIntents(
        context: Context,
        sdkInt: Int = Build.VERSION_CODES.O,
    ): List<Intent> {
        val packageUri = Uri.fromParts("package", context.packageName, null)
        return buildList {
            if (sdkInt >= Build.VERSION_CODES.O) {
                add(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    },
                )
            }
            add(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = packageUri
                },
            )
        }
    }
}
