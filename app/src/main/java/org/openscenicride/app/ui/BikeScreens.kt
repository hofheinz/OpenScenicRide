// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ui

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import org.openscenicride.app.ble.BikeConnection
import org.openscenicride.app.ble.BikeScanner
import org.openscenicride.app.ui.theme.MetricTextStyle
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun BikeScreen(vm: MainViewModel, status: BikeConnection.Status) {
    when (status) {
        is BikeConnection.Status.Connected -> LiveScreen(vm, status, reconnecting = false)
        is BikeConnection.Status.Reconnecting -> LiveScreen(vm, status.last, reconnecting = true)
        is BikeConnection.Status.Connecting -> ConnectingScreen(status, onCancel = vm::disconnect)
        is BikeConnection.Status.Failed -> ConnectScreen(vm, status.message)
        BikeConnection.Status.Idle -> ConnectScreen(vm, null)
    }
}

// ------------------------------------------------------------------------------------ connect

@Composable
private fun ConnectScreen(vm: MainViewModel, error: String?) {
    val saved by vm.savedBike.collectAsStateWithLifecycle()
    val protocol by vm.protocol.collectAsStateWithLifecycle()
    val ride by vm.ride.collectAsStateWithLifecycle()
    val results by vm.scanner.results.collectAsStateWithLifecycle()
    val scanning by vm.scanner.scanning.collectAsStateWithLifecycle()

    var bluetoothOn by remember { mutableStateOf(vm.scanner.isBluetoothEnabled) }
    LaunchedEffect(Unit) {
        while (true) {
            bluetoothOn = vm.scanner.isBluetoothEnabled
            delay(1000)
        }
    }
    val enableBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        bluetoothOn = vm.scanner.isBluetoothEnabled
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = MAX_CONTENT_WIDTH).fillMaxSize(),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Connect your bike", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        "Pedal to wake the console. Close E-Connected, Kinomap and QZ first: " +
                            "the bike talks to one app at a time.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (SCANNING_NEEDS_LOCATION) {
                        Text(
                            "On this Android version, Location must be switched on (in the quick settings) " +
                                "for the bike to show up. The app does not use your location.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            if (error != null) {
                item { Notice(error, isError = true) }
            }

            if (!bluetoothOn) {
                item {
                    Panel {
                        Text("Bluetooth is off", style = MaterialTheme.typography.titleMedium)
                        Button(onClick = { enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }) {
                            Text("Turn on Bluetooth")
                        }
                    }
                }
            }

            saved?.let { bike ->
                item {
                    Panel {
                        Text("Your bike", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(bike.name, style = MaterialTheme.typography.titleLarge)
                        Button(onClick = { vm.connect(bike.address, bike.name) }, enabled = bluetoothOn) {
                            Text("Connect")
                        }
                    }
                }
            }

            // A route can be opened (or handed over from another app) before the bike is connected.
            item { RoutePanel(vm, ride) }

            item { ProtocolPicker(protocol, vm::setProtocol) }

            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (scanning) {
                        OutlinedButton(onClick = vm::stopScan) { Text("Stop scanning") }
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                    } else {
                        Button(onClick = vm::startScan, enabled = bluetoothOn) {
                            Text(if (saved == null) "Find my bike" else "Find another bike")
                        }
                    }
                }
            }

            items(results, key = { it.address }) { found ->
                DeviceRow(found) { vm.connect(found.address, found.name) }
            }
        }
    }
}

/** Lists and forms stay readable on tablets: no wider than this, centred. */
internal val MAX_CONTENT_WIDTH = 720.dp

@Composable
private fun ProtocolPicker(selected: BikeConnection.Protocol, onSelect: (BikeConnection.Protocol) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Protocol", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BikeConnection.Protocol.entries.forEach { p ->
                val label = when (p) {
                    BikeConnection.Protocol.AUTO -> "Automatic"
                    BikeConnection.Protocol.FTMS -> "FTMS"
                    BikeConnection.Protocol.DOMYOS -> "Domyos"
                }
                if (p == selected) {
                    Button(onClick = { onSelect(p) }) { Text(label) }
                } else {
                    OutlinedButton(onClick = { onSelect(p) }) { Text(label) }
                }
            }
        }
        Text(
            "Automatic uses the Domyos protocol when the bike offers it, as QZ does, and FTMS otherwise.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DeviceRow(found: BikeScanner.Found, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Surface(
        modifier = Modifier.fillMaxWidth().clip(shape).clickable(onClick = onClick),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(found.name ?: "Unnamed device", style = MaterialTheme.typography.titleMedium)
                Text(
                    found.address,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val tags = buildList {
                    if (found.advertisesFtms) add("FTMS")
                    if (found.looksLikeDomyos) add("Domyos")
                }
                if (tags.isNotEmpty()) {
                    Text(
                        tags.joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Text("${found.rssi} dBm", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ConnectingScreen(status: BikeConnection.Status.Connecting, onCancel: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        Text(status.deviceName, style = MaterialTheme.typography.headlineSmall)
        Text(status.step, style = MaterialTheme.typography.bodyLarge)
        Text(
            "Keep pedalling so the console stays awake.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        OutlinedButton(onClick = onCancel) { Text("Cancel") }
    }
}

// ------------------------------------------------------------------------------------ live

@Composable
private fun LiveScreen(vm: MainViewModel, status: BikeConnection.Status.Connected, reconnecting: Boolean) {
    val data by vm.connection.data.collectAsStateWithLifecycle()
    val sim by vm.sim.collectAsStateWithLifecycle()
    val ride by vm.ride.collectAsStateWithLifecycle()
    val usesBikeSimulation = sim.useBikeSimulation && status.canSimulateGrade
    val onRoute = ride.route != null

    // Wide screens (tablets, phones in landscape): figures on the left, route and hills on the
    // right, each scrolling on its own. Narrow screens: one column.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val figures: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(status.deviceName, style = MaterialTheme.typography.headlineSmall)
                    Text(
                        if (reconnecting) "Reconnecting…" else "Connected via ${status.driverLabel}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(onClick = vm::disconnect) { Text("Disconnect") }
            }

            if (reconnecting) {
                Notice(
                    "The console switched its Bluetooth off, as it does about 15 s after the pedals stop. " +
                        "Pedal to wake it: the app reconnects by itself and your ride carries on where you stopped.",
                    isError = false,
                )
            }

            MetricRow {
                Metric("Virtual speed", sim.virtualSpeedKmh.format(1), "km/h", Modifier.weight(1f), emphasized = true)
                Metric("Bike speed", data.speedKmh?.format(1), "km/h", Modifier.weight(1f))
            }
            MetricRow {
                Metric("Cadence", data.cadenceRpm?.format(0), "rpm", Modifier.weight(1f))
                Metric(
                    "Power",
                    data.powerW?.let { (if (data.powerIsEstimated) "≈" else "") + it.format(0) },
                    "W",
                    Modifier.weight(1f),
                )
            }
            MetricRow {
                Metric("Resistance", data.resistanceLevel?.toString(), "of ${status.resistanceRange.last}", Modifier.weight(1f))
                Metric("Heart rate", data.heartRateBpm?.toString(), "bpm", Modifier.weight(1f))
            }
            MetricRow {
                Metric("Virtual distance", sim.virtualDistanceKm.format(2), "km", Modifier.weight(1f))
                Metric("Bike distance", data.distanceKm?.format(2), "km", Modifier.weight(1f))
            }
            if (data.powerIsEstimated) {
                Text(
                    "≈ Power is estimated from resistance and cadence, the way QZ does it, because the bike " +
                        "has not reported its own figure yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Resistance", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Last requested: ${sim.requestedLevel ?: "none"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    FilledTonalButton(onClick = { vm.changeResistance(-1) }) { Text("−", style = MaterialTheme.typography.titleLarge) }
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(onClick = { vm.changeResistance(1) }) { Text("+", style = MaterialTheme.typography.titleLarge) }
                }
            }
        }
        val routeAndHills: @Composable () -> Unit = {
            RoutePanel(vm, ride, showResistanceHint = !sim.autoResistance && !usesBikeSimulation)

            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Hills", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (onRoute) {
                                "The route sets the grade. Virtual speed follows your power and the grade, for a 75 kg rider."
                            } else {
                                "Without a route, set a grade by hand. Virtual speed follows your power and this grade, " +
                                    "for a 75 kg rider."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        String.format(Locale.getDefault(), "%+.1f %%", sim.gradePercent),
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
                if (!onRoute) {
                    Slider(
                        value = sim.gradePercent.toFloat(),
                        onValueChange = { vm.setGrade((it * 2).roundToInt() / 2.0) },
                        valueRange = -10f..15f,
                    )
                }
                SwitchRow("Change resistance with the grade", sim.autoResistance, vm::setAutoResistance)
                if (status.canSimulateGrade) {
                    SwitchRow("Let the bike turn grade into resistance (FTMS simulation)", sim.useBikeSimulation, vm::setUseBikeSimulation)
                }
                if (sim.autoResistance && !usesBikeSimulation) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Level on a flat road", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = { vm.changeFlatLevel(-1) }) { Text("−") }
                        Text(
                            sim.flatLevel.toString(),
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        )
                        OutlinedButton(onClick = { vm.changeFlatLevel(1) }) { Text("+") }
                    }
                }
            }
        }
        if (maxWidth >= TWO_PANE_MIN_WIDTH) {
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) { figures() }
                Column(
                    modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) { routeAndHills() }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                figures()
                routeAndHills()
            }
        }
    }
}

/** From this width on, the live screen uses two columns. */
private val TWO_PANE_MIN_WIDTH = 720.dp


// ------------------------------------------------------------------------------------ parts

@Composable
private fun MetricRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

@Composable
private fun Metric(label: String, value: String?, unit: String, modifier: Modifier = Modifier, emphasized: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = if (emphasized) colors.primary else colors.surfaceVariant,
        contentColor = if (emphasized) colors.onPrimary else colors.onSurface,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(value ?: "–", style = MetricTextStyle, maxLines = 1)
                Spacer(Modifier.width(6.dp))
                Text(
                    unit,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
        }
    }
}

@Composable
internal fun Panel(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
internal fun Notice(message: String, isError: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = if (isError) colors.errorContainer else colors.surfaceVariant,
        contentColor = if (isError) colors.onErrorContainer else colors.onSurface,
    ) {
        Text(message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp))
    }
}

internal fun Double.format(decimals: Int): String = String.format(Locale.getDefault(), "%.${decimals}f", this)
