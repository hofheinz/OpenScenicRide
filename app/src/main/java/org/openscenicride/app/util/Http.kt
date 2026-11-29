// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.util

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/** Plain HTTPS GET for the open web services the app uses. Blocking: call it off the main thread. */
object Http {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 60_000

    fun get(url: String, userAgent: String, accept: String = "application/json"): String {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", userAgent)
            connection.setRequestProperty("Accept", accept)
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("${connection.url.host} answered HTTP $code")
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
