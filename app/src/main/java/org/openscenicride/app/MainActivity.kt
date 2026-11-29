// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModelProvider
import org.openscenicride.app.log.AppLog
import org.openscenicride.app.ui.AppRoot
import org.openscenicride.app.ui.MainViewModel
import org.openscenicride.app.ui.theme.OpenScenicRideTheme

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by lazy { ViewModelProvider(this)[MainViewModel::class.java] }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Only for a fresh start: after a rotation the intent has already been handled.
        if (savedInstanceState == null) openRouteFrom(intent)
        setContent {
            OpenScenicRideTheme {
                AppRoot(vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openRouteFrom(intent)
    }

    private fun sharedStream(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }

    /** A GPX file opened in a file manager ("View") or shared from another app ("Send"). */
    private fun openRouteFrom(intent: Intent) {
        val uri: Uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> sharedStream(intent)
            else -> null
        } ?: return
        AppLog.d("App", "Route handed over by another app (${intent.action}, ${intent.type})")
        vm.openRoute(uri)
    }
}
