package com.greenbugx.ansimuz.ui.components

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.greenbugx.ansimuz.core.platform.AppPermissions
import com.greenbugx.ansimuz.ui.theme.AnsimuzMotion
import com.greenbugx.ansimuz.ui.theme.rememberReducedMotion

/**
 * First-install prompt requesting only the runtime permissions and OS
 * exemptions ANSImuz needs for reliable lock-screen controls and uninterrupted
 * background audio playback.
 */
@Composable
fun PermissionsOnboardingDialog(onFinished: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var snapshot by remember { mutableStateOf(AppPermissions.snapshot(context)) }
    var askedNotificationOnce by remember { mutableStateOf(false) }
    var chainBatteryAfterNotification by remember { mutableStateOf(false) }

    fun refreshSnapshot(autoCloseIfReady: Boolean = true) {
        val next = AppPermissions.snapshot(context)
        snapshot = next
        if (autoCloseIfReady && next.allGranted) {
            AppPermissions.markOnboardingCompleted(context)
            onFinished()
        }
    }

    val settingsLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) {
            refreshSnapshot(autoCloseIfReady = true)
        }

    fun launchFirstSupported(intents: List<Intent>) {
        for (intent in intents) {
            try {
                settingsLauncher.launch(intent)
                return
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
    }

    fun launchBatteryExemption() {
        launchFirstSupported(AppPermissions.batteryOptimizationIntents(context))
    }

    val notificationLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            val shouldContinueChain = chainBatteryAfterNotification
            chainBatteryAfterNotification = false
            val next = AppPermissions.snapshot(context)
            snapshot = next
            if (next.allGranted) {
                AppPermissions.markOnboardingCompleted(context)
                onFinished()
                return@rememberLauncherForActivityResult
            }
            if (shouldContinueChain && next.requiresBatteryExemption && !next.batteryOptimizationIgnored) {
                launchBatteryExemption()
            } else if (!granted && askedNotificationOnce) {
                val activity = context as? Activity
                val canShowRationale =
                    activity != null &&
                        ActivityCompat.shouldShowRequestPermissionRationale(
                            activity,
                            Manifest.permission.POST_NOTIFICATIONS,
                        )
                if (!canShowRationale && !shouldContinueChain) {
                    launchFirstSupported(AppPermissions.notificationSettingsIntents(context))
                }
            }
        }

    fun requestNotifications(continueToBattery: Boolean) {
        if (!snapshot.requiresNotificationPermission || snapshot.notificationsGranted) {
            if (continueToBattery && snapshot.requiresBatteryExemption && !snapshot.batteryOptimizationIgnored) {
                launchBatteryExemption()
            }
            return
        }
        val activity = context as? Activity
        if (askedNotificationOnce &&
            activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                Manifest.permission.POST_NOTIFICATIONS,
            )
        ) {
            launchFirstSupported(AppPermissions.notificationSettingsIntents(context))
            return
        }
        askedNotificationOnce = true
        chainBatteryAfterNotification = continueToBattery
        notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    refreshSnapshot(autoCloseIfReady = true)
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Dialog(
        onDismissRequest = {
            AppPermissions.markOnboardingCompleted(context)
            onFinished()
        },
        properties =
            DialogProperties(
                dismissOnBackPress = true,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
            ),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(28.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            tonalElevation = 0.dp,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp, vertical = 22.dp),
            ) {
                Text(
                    text = "Playback permissions",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Allow these permissions so ANSImuz keeps music playing smoothly with lock-screen controls.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (snapshot.requiresNotificationPermission) {
                        PermissionItemRow(
                            icon = AnsimuzIcons.Bell,
                            title = "Playback notifications",
                            description = "Show media controls in notifications and on the lock screen.",
                            granted = snapshot.notificationsGranted,
                            onClick = { requestNotifications(continueToBattery = false) },
                        )
                    }
                    if (snapshot.requiresBatteryExemption) {
                        PermissionItemRow(
                            icon = AnsimuzIcons.BatteryUnlimited,
                            title = "Background playback",
                            description = "Prevent Android battery limits from pausing audio when the screen is off.",
                            granted = snapshot.batteryOptimizationIgnored,
                            onClick = { launchBatteryExemption() },
                        )
                    }
                }

                Spacer(Modifier.height(20.dp))

                val needsNotifications = snapshot.requiresNotificationPermission && !snapshot.notificationsGranted
                val needsBattery = snapshot.requiresBatteryExemption && !snapshot.batteryOptimizationIgnored
                val primaryLabel =
                    when {
                        needsNotifications && needsBattery -> "Allow all"
                        needsNotifications -> "Allow notifications"
                        needsBattery -> "Allow background playback"
                        else -> "Continue"
                    }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            AppPermissions.markOnboardingCompleted(context)
                            onFinished()
                        },
                    ) {
                        Text(
                            text = "Not now",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(
                        onClick = {
                            when {
                                needsNotifications -> requestNotifications(continueToBattery = true)
                                needsBattery -> launchBatteryExemption()
                                else -> {
                                    AppPermissions.markOnboardingCompleted(context)
                                    onFinished()
                                }
                            }
                        },
                        shape = RoundedCornerShape(18.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                    ) {
                        Text(
                            text = primaryLabel,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionItemRow(
    icon: ImageVector,
    title: String,
    description: String,
    granted: Boolean,
    onClick: () -> Unit,
) {
    val reducedMotion = rememberReducedMotion()
    val containerColor by animateColorAsState(
        targetValue =
            if (granted) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
            },
        animationSpec = if (reducedMotion) tween(0) else AnsimuzMotion.colorTween(),
        label = "perm_row_bg",
    )
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .clickable(enabled = !granted, onClick = onClick),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                shape = CircleShape,
                modifier = Modifier.size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (granted) AnsimuzIcons.Check else icon,
                        contentDescription = null,
                        tint =
                            if (granted) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusPill(
                text = if (granted) "Allowed" else "Allow",
                containerColor =
                    if (granted) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                contentColor =
                    if (granted) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
            )
        }
    }
}
