// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.log

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import org.openscenicride.app.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object LogExport {

    fun header(): String =
        "OpenScenicRide ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})\n" +
            "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n\n"

    /** Writes the whole log to a text file and opens the Android share sheet for it. */
    fun share(context: Context) {
        val dir = File(context.cacheDir, "logs").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val file = File(dir, "openscenicride-log-$stamp.txt")
        file.writeText(header() + AppLog.snapshot().joinToString("\n"))
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "OpenScenicRide log $stamp")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share log"))
    }

    /** Copies the most recent lines to the clipboard, for pasting into a chat. */
    fun copyRecent(context: Context, lineCount: Int) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        val text = header() + AppLog.tail(lineCount).joinToString("\n")
        clipboard.setPrimaryClip(ClipData.newPlainText("OpenScenicRide log", text))
    }
}
