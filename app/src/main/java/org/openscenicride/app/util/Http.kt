// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.util

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/**
 * An HTTP answer other than 200, with the server's Retry-After (seconds) when it sent one and
 * the start of the error text it sent ([body], for the log and for services such as BRouter
 * that explain the error there).
 */
class HttpStatusException(val code: Int, val host: String, val retryAfterS: Long?, val body: String? = null) :
    IOException("$host answered HTTP $code" + (body?.takeIf { it.isNotBlank() }?.let { ": " + it.trim().take(200) } ?: ""))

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
                throw statusError(connection, code)
            }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    /** HTML-form POST (`application/x-www-form-urlencoded`), answered with text. */
    fun postForm(url: String, form: Map<String, String>, userAgent: String, accept: String = "application/json"): String {
        val body = form.entries.joinToString("&") { (k, v) ->
            java.net.URLEncoder.encode(k, "UTF-8") + "=" + java.net.URLEncoder.encode(v, "UTF-8")
        }.toByteArray(Charsets.UTF_8)
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("User-Agent", userAgent)
            connection.setRequestProperty("Accept", accept)
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw statusError(connection, code)
            }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun statusError(connection: HttpURLConnection, code: Int): HttpStatusException {
        val body = runCatching {
            // Read by hand: InputStream.readNBytes needs Android 13.
            connection.errorStream?.use { s ->
                val buf = ByteArray(MAX_ERROR_BYTES)
                var n = 0
                while (n < buf.size) { val k = s.read(buf, n, buf.size - n); if (k < 0) break; n += k }
                String(buf, 0, n, Charsets.UTF_8)
            }
        }.getOrNull()
        return HttpStatusException(code, connection.url.host, connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull(), body)
    }

    private const val MAX_ERROR_BYTES = 600

    /** Raw bytes, for photos. */
    fun getBytes(url: String, userAgent: String): ByteArray {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", userAgent)
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw statusError(connection, code)
            }
            return connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }
}
