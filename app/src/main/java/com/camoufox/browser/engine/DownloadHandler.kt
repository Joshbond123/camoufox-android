package com.camoufox.browser.engine

import android.content.Context
import android.util.Log
import com.camoufox.browser.data.BrowserDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.net.URLDecoder

/**
 * Streams download responses to the app's downloads directory and records
 * them in the database. No DownloadManager, no external app, no network
 * beyond the page's own response — the file arrives on the session's stream.
 */
class DownloadHandler(private val context: Context, private val database: BrowserDatabase) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val downloadsDir: File
        get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "Downloads").apply { mkdirs() }

    fun enqueue(tabId: String, response: WebResponse) {
        scope.launch {
            try {
                val url = response.uri ?: "unknown"
                val disposition = response.headers?.get("Content-Disposition")
                val name = fileNameFrom(disposition) ?: fileNameFromUrl(url) ?: "download.bin"
                val mime = response.headers?.get("Content-Type")?.substringBefore(";")?.trim()
                val total = response.headers?.get("Content-Length")?.toLongOrNull() ?: -1L

                val target = uniqueFile(name)
                val id = database.insertDownload(url, target.name, mime, target.absolutePath, total)

                var written = 0L
                response.body?.use { input ->
                    target.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            written += read
                        }
                    }
                }
                database.updateDownloadProgress(id, written, finished = true)
                Log.i(TAG, "Downloaded $url -> ${target.absolutePath} ($written bytes)")
            } catch (e: Exception) {
                Log.w(TAG, "Download failed", e)
            }
        }
    }

    private fun uniqueFile(name: String): File {
        val clean = name.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim().ifEmpty { "download.bin" }
        var candidate = File(downloadsDir, clean)
        var index = 1
        while (candidate.exists()) {
            val dot = clean.lastIndexOf('.')
            candidate = if (dot > 0) {
                File(downloadsDir, "${clean.substring(0, dot)} ($index)${clean.substring(dot)}")
            } else {
                File(downloadsDir, "$clean ($index)")
            }
            index++
        }
        return candidate
    }

    companion object {
        private const val TAG = "Downloads"

        fun fileNameFrom(disposition: String?): String? {
            if (disposition == null) return null
            val star = Regex("filename\\*\\s*=\\s*UTF-8''([^;]+)", RegexOption.IGNORE_CASE)
                .find(disposition)?.groupValues?.get(1)
            if (star != null) return URLDecoder.decode(star, "UTF-8")
            val plain = Regex("filename\\s*=\\s*\"?([^\";]+)", RegexOption.IGNORE_CASE)
                .find(disposition)?.groupValues?.get(1)
            return plain?.trim()
        }

        fun fileNameFromUrl(url: String): String? = try {
            val path = url.substringAfterLast('/').substringBefore('?').substringBefore('#')
            path.takeIf { it.isNotEmpty() && it.contains('.') }?.let { URLDecoder.decode(it, "UTF-8") }
        } catch (e: Exception) {
            null
        }
    }
}
