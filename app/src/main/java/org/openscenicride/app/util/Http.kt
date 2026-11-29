// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.util

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/** An HTTP answer other than 200, with the server's Retry-After (seconds) when it sent one. */
class HttpStatusException(val code: Int, val host: String, val retryAfterS: Long?) :
    IOException("$host answered HTTP $code")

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
            if (code != HttpURLConnection.HTTP_OK) {
                throw HttpStatusException(code, connection.url.host, connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull())
            }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    /** Raw bytes, for photos. */
    fun getBytes(url: String, userAgent: String): ByteArray {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", userAgent)
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw HttpStatusException(code, connection.url.host, connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull())
            }
            return connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }
}
