// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// "Larch and lake": autumn larches above a mountain lake at dusk. Dark is the main look,
// since the app runs on a handlebar in a dim room; light mode follows the system setting.
private val Larch = Color(0xFFE0B45A)
private val LarchDeep = Color(0xFF8A6214)
private val Lake = Color(0xFF13202A)
private val LakeShallow = Color(0xFF1C2E3A)
private val Glacier = Color(0xFF9CC3D5)
private val GlacierDeep = Color(0xFF2F6A85)
private val Snow = Color(0xFFEEF3F5)
private val Moss = Color(0xFF7E9C5A)
private val Scree = Color(0xFF5C6B73)

private val DarkColors = darkColorScheme(
    primary = Larch,
    onPrimary = Color(0xFF2A1E00),
    secondary = Glacier,
    onSecondary = Color(0xFF0E2430),
    tertiary = Moss,
    background = Lake,
    onBackground = Snow,
    surface = Lake,
    onSurface = Snow,
    surfaceVariant = LakeShallow,
    onSurfaceVariant = Color(0xFFB4C4CC),
    outline = Scree,
    error = Color(0xFFFF9C8F),
    onError = Color(0xFF3A0A04),
    errorContainer = Color(0xFF5A1D15),
    onErrorContainer = Color(0xFFFFDAD4),
)

private val LightColors = lightColorScheme(
    primary = LarchDeep,
    onPrimary = Color.White,
    secondary = GlacierDeep,
    onSecondary = Color.White,
    tertiary = Moss,
    background = Snow,
    onBackground = Lake,
    surface = Snow,
    onSurface = Lake,
    surfaceVariant = Color(0xFFDCE6EA),
    onSurfaceVariant = Color(0xFF3D4D55),
    outline = Color(0xFF8A9AA2),
)

@Composable
fun OpenScenicRideTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content,
    )
}

/** Large figures that stay readable at arm's length. Tabular digits keep them from jumping. */
val MetricTextStyle = TextStyle(
    fontSize = 44.sp,
    lineHeight = 48.sp,
    fontWeight = FontWeight.SemiBold,
    fontFeatureSettings = "tnum",
)
