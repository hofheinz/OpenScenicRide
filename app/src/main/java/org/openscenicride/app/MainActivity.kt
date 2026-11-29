// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import org.openscenicride.app.ui.AppRoot
import org.openscenicride.app.ui.theme.OpenScenicRideTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            OpenScenicRideTheme {
                AppRoot()
            }
        }
    }
}
