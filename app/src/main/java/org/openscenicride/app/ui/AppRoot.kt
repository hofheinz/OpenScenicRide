// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import org.openscenicride.app.ble.BikeConnection
import org.openscenicride.app.log.AppLog

/** Android 12+ has Bluetooth permissions of its own; older versions want location for scanning. */
private val BLUETOOTH_PERMISSIONS: Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }

/** True on Android 11 and older, where scanning needs the location permission and Location on. */
internal val SCANNING_NEEDS_LOCATION: Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S

private enum class Screen(val title: String) { BIKE("Bike"), RIDES("Rides"), LOG("Log") }

@Composable
fun AppRoot(vm: MainViewModel = viewModel()) {
    val context = LocalContext.current
    fun permissionsGranted() = BLUETOOTH_PERMISSIONS.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    var hasPermissions by remember { mutableStateOf(permissionsGranted()) }
    var askedBefore by rememberSaveable { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        AppLog.d("App", "Permission result: $result")
        askedBefore = true
        hasPermissions = permissionsGranted()
    }
    // Notice permissions granted in the system settings while the app was in the background.
    LaunchedEffect(hasPermissions) {
        while (!hasPermissions) {
            delay(1000)
            hasPermissions = permissionsGranted()
        }
    }

    val status by vm.connection.status.collectAsStateWithLifecycle()
    val rideViewOpen by vm.rideViewOpen.collectAsStateWithLifecycle()
    val keepAwake = status is BikeConnection.Status.Connected ||
        status is BikeConnection.Status.Connecting ||
        status is BikeConnection.Status.Reconnecting ||
        rideViewOpen
    // Android 13+: ask once for notifications when the bike first connects, so the "ride in
    // progress" notice of background riding can show. Declining changes nothing else.
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        AppLog.d("App", "Notification permission: $granted")
    }
    var askedNotifications by rememberSaveable { mutableStateOf(false) }
    val connected = status is BikeConnection.Status.Connected
    LaunchedEffect(connected) {
        if (connected && !askedNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askedNotifications = true
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val view = LocalView.current
    DisposableEffect(keepAwake) {
        view.keepScreenOn = keepAwake
        onDispose { view.keepScreenOn = false }
    }

    var screen by rememberSaveable { mutableStateOf(Screen.BIKE) }
    // Back: from the Rides or Log tab to the Bike tab; only the Bike tab lets back leave the app.
    // Screens inside a tab (such as the ride preview) register their own handlers later, so
    // theirs run first.
    BackHandler(enabled = screen != Screen.BIKE) { screen = Screen.BIKE }
    // When a photo ride has been built, show it on the Bike tab.
    val rideReady by vm.rideReady.collectAsStateWithLifecycle()
    var handledRideReady by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(rideReady) {
        if (rideReady > handledRideReady) {
            handledRideReady = rideReady
            screen = Screen.BIKE
        }
    }

    // The ride view takes the whole screen, above the tabs; back returns to them.
    if (rideViewOpen) {
        RideScreen(vm)
        return
    }

    Scaffold(topBar = { TopBar(screen) { screen = it } }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                screen == Screen.LOG -> LogScreen()
                screen == Screen.RIDES -> RidesScreen(vm)
                !hasPermissions -> PermissionScreen(
                    askedBefore = askedBefore,
                    onRequest = { permissionLauncher.launch(BLUETOOTH_PERMISSIONS) },
                    onOpenSettings = {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            ),
                        )
                    },
                )
                else -> BikeScreen(vm, status)
            }
        }
    }
}

@Composable
private fun TopBar(selected: Screen, onSelect: (Screen) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.background) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "OpenScenicRide",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f).padding(start = 8.dp),
            )
            Screen.entries.forEach { s ->
                if (s == selected) {
                    FilledTonalButton(onClick = { onSelect(s) }) { Text(s.title) }
                } else {
                    TextButton(onClick = { onSelect(s) }) { Text(s.title) }
                }
            }
        }
    }
}

@Composable
private fun PermissionScreen(askedBefore: Boolean, onRequest: () -> Unit, onOpenSettings: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            if (SCANNING_NEEDS_LOCATION) "Allow location for Bluetooth" else "Allow nearby devices",
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            if (SCANNING_NEEDS_LOCATION) {
                "On this Android version, finding Bluetooth devices requires the location permission. " +
                    "OpenScenicRide only uses it to find your exercise bike; it does not use your location."
            } else {
                "OpenScenicRide needs the “Nearby devices” permission to find your exercise bike and " +
                    "talk to it over Bluetooth. It does not use your location."
            },
            style = MaterialTheme.typography.bodyLarge,
        )
        Button(onClick = onRequest) { Text("Allow Bluetooth access") }
        if (askedBefore) {
            Text(
                if (SCANNING_NEEDS_LOCATION) {
                    "If Android no longer asks, allow “Location” in the app settings."
                } else {
                    "If Android no longer asks, allow “Nearby devices” in the app settings."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onOpenSettings) { Text("Open app settings") }
        }
    }
}
