// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.imagery

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.openscenicride.app.log.AppLog
import org.openscenicride.app.util.Http
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/**
 * Downloads street photos and keeps them: decoded in memory for the next few seconds of a ride,
 * and as files on disk so a ride or preview does not download them twice. Asking for the same
 * photo twice while it is still loading waits for the one download.
 */
class PhotoLoader(context: Context, private val userAgent: String) {

    private val dir = File(context.cacheDir, "photos").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val inFlight = HashMap<String, Deferred<Bitmap?>>()
    private val failuresLogged = AtomicInteger()
    private val writesSinceTrim = AtomicInteger()

    /** At most a few downloads at once, so a burst of requests cannot starve the one on screen. */
    private val downloads = java.util.concurrent.Semaphore(MAX_PARALLEL_DOWNLOADS)

    private val memory = object : LruCache<String, Bitmap>(MEMORY_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    /** The photo if it is already decoded, without waiting. */
    fun cached(url: String): Bitmap? = memory.get(url)

    private val errors = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Why the last attempt to load [url] failed, if it did ("storage7.openstreetcam.org answered HTTP 502"). */
    fun errorFor(url: String): String? = errors[url]

    /** The first of [urls] that loads (alternative addresses of one photo), or null. */
    suspend fun loadFirst(urls: List<String>): Bitmap? {
        for (url in urls) load(url)?.let { return it }
        return null
    }

    /** The photo, from memory, disk or the network; null if it cannot be loaded. */
    suspend fun load(url: String): Bitmap? {
        memory.get(url)?.let { return it }
        val job = mutex.withLock { inFlight.getOrPut(url) { scope.async { fetch(url) } } }
        return try {
            job.await()
        } finally {
            mutex.withLock { if (inFlight[url] === job) inFlight.remove(url) }
        }
    }

    fun close() = scope.cancel()

    private fun fetch(url: String): Bitmap? {
        val file = File(dir, keyOf(url))
        val bytes = try {
            if (url.startsWith("file:")) {
                // A photo kept offline with a favourite.
                File(java.net.URI(url)).readBytes()
            } else if (file.exists()) {
                file.setLastModified(System.currentTimeMillis())
                file.readBytes()
            } else {
                downloads.acquire()
                val fetched = try {
                    Http.getBytes(url, userAgent)
                } finally {
                    downloads.release()
                }
                fetched.also { data ->
                    file.writeBytes(data)
                    if (writesSinceTrim.incrementAndGet() >= TRIM_EVERY_WRITES) {
                        writesSinceTrim.set(0)
                        trimDisk()
                    }
                }
            }
        } catch (e: Exception) {
            errors[url] = e.message ?: e::class.java.simpleName
            if (failuresLogged.incrementAndGet() <= MAX_FAILURES_LOGGED) {
                AppLog.w(TAG, "Could not load $url: ${e.message ?: e::class.java.simpleName}")
            }
            return null
        }
        // RGB_565 halves the memory of a photo; street photos have no transparency.
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (bitmap == null) {
            errors[url] = "not an image (${bytes.size} bytes${String(bytes, 0, minOf(bytes.size, 60)).let { t -> if (t.all { it.code in 9..126 }) ": " + t.trim() else "" }})"
            AppLog.w(TAG, "Could not decode $url (${errors[url]})")
            if (!url.startsWith("file:")) file.delete()
            return null
        }
        errors.remove(url)
        memory.put(url, bitmap)
        return bitmap
    }

    /** Keeps the disk cache under [DISK_MAX_BYTES] by deleting the least recently used photos. */
    private fun trimDisk() {
        val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= DISK_TARGET_BYTES) break
            total -= f.length()
            f.delete()
        }
    }

    private fun keyOf(url: String): String =
        MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) } + ".jpg"

    companion object {
        private const val TAG = "Photos"
        private const val MEMORY_BYTES = 64 * 1024 * 1024
        private const val DISK_MAX_BYTES = 400L * 1024 * 1024
        private const val DISK_TARGET_BYTES = DISK_MAX_BYTES * 3 / 4
        private const val TRIM_EVERY_WRITES = 25
        private const val MAX_FAILURES_LOGGED = 5
        private const val MAX_PARALLEL_DOWNLOADS = 4
    }
}
