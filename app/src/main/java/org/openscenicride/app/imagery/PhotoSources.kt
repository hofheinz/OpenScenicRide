// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.imagery

/** The photo services a search uses. */
enum class PhotoSources(val label: String, val names: Set<String>) {
    BOTH("Both", setOf(PanoramaxProvider.NAME, KartaViewProvider.NAME)),
    PANORAMAX("Panoramax", setOf(PanoramaxProvider.NAME)),
    KARTAVIEW("KartaView", setOf(KartaViewProvider.NAME)),
    ;

    companion object {
        /** A provider for each service name. */
        fun provider(name: String, userAgent: String): ImageryProvider = when (name) {
            KartaViewProvider.NAME -> KartaViewProvider(userAgent)
            else -> PanoramaxProvider(userAgent)
        }
    }
}
