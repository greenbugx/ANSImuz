package com.greenbugx.ansimuz.core.platform

import android.os.Build
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppPermissionsTest {
    @Test
    fun snapshotAllGrantedRequiresNotificationsOnTiramisuAndBatteryOnMarshmallow() {
        val neitherGranted =
            AppPermissionSnapshot(
                requiresNotificationPermission = true,
                notificationsGranted = false,
                requiresBatteryExemption = true,
                batteryOptimizationIgnored = false,
            )
        assertFalse(neitherGranted.allGranted)

        val onlyNotifications = neitherGranted.copy(notificationsGranted = true)
        assertFalse(onlyNotifications.allGranted)

        val onlyBattery = neitherGranted.copy(batteryOptimizationIgnored = true)
        assertFalse(onlyBattery.allGranted)

        val bothGranted =
            neitherGranted.copy(
                notificationsGranted = true,
                batteryOptimizationIgnored = true,
            )
        assertTrue(bothGranted.allGranted)
    }

    @Test
    fun snapshotIgnoresNotificationRequirementBelowTiramisuAndBatteryBelowMarshmallow() {
        val preTiramisu =
            AppPermissionSnapshot(
                requiresNotificationPermission = false,
                notificationsGranted = false,
                requiresBatteryExemption = true,
                batteryOptimizationIgnored = true,
            )
        assertTrue(preTiramisu.allGranted)

        val legacy =
            AppPermissionSnapshot(
                requiresNotificationPermission = false,
                notificationsGranted = false,
                requiresBatteryExemption = false,
                batteryOptimizationIgnored = false,
            )
        assertTrue(legacy.allGranted)
        assertTrue(Build.VERSION_CODES.TIRAMISU > Build.VERSION_CODES.M)
    }
}
