// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.openscenicride.app.log.AppLog
import org.openscenicride.app.log.LogExport

@Composable
fun LogScreen() {
    val context = LocalContext.current
    var lines by remember { mutableStateOf(AppLog.snapshot()) }
    var follow by remember { mutableStateOf(true) }
    val listState = rememberLazyListState()

    // Refresh at most a few times per second; the Domyos driver logs a lot.
    LaunchedEffect(Unit) {
        var seen = -1L
        while (true) {
            val revision = AppLog.revision.value
            if (revision != seen) {
                seen = revision
                lines = withContext(Dispatchers.Default) { AppLog.snapshot() }
            }
            delay(700)
        }
    }
    LaunchedEffect(lines.size, follow) {
        if (follow && lines.isNotEmpty()) listState.scrollToItem(lines.lastIndex)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = { LogExport.share(context) }) { Text("Share log") }
            OutlinedButton(onClick = {
                LogExport.copyRecent(context, 400)
                Toast.makeText(context, "Last 400 lines copied", Toast.LENGTH_SHORT).show()
            }) { Text("Copy recent") }
            OutlinedButton(onClick = { AppLog.clear() }) { Text("Clear") }
        }
        Row(
            modifier = Modifier.padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = follow, onCheckedChange = { follow = it })
            Text("Follow new lines", style = MaterialTheme.typography.bodyMedium)
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
        ) {
            items(lines.size) { index ->
                Text(
                    lines[index],
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                )
            }
        }
    }
}
