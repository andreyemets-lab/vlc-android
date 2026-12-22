// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import tvfork.http.UserAgent
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/** @property type MIME type of the image */
class LogoFile(val file: File, val type: String)

/**
 * Channel logos, kept in memory and in the cache folder.
 */
object ChannelLogos {

    private const val MEMORY_SIZE = 8 * 1024 * 1024
    private const val MAX_FILE_SIZE = 2L * 1024 * 1024
    private const val MAX_PIXELS = 192
    private const val PARALLEL_DOWNLOADS = 4
    private const val RETRY_DELAY = 10 * 60_000L

    private val memory = object : LruCache<String, Bitmap>(MEMORY_SIZE) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** Dead links are common: they aren't tried again before a while. The value is the time of the failure */
    private val failures = ConcurrentHashMap<String, Long>()
    private val downloads = Semaphore(PARALLEL_DOWNLOADS)

    fun cached(url: String?): Bitmap? = url?.let { memory.get(it) }

    suspend fun load(context: Context, url: String): Bitmap? = cached(url) ?: read(context, url) { file, options ->
        options.inSampleSize = max(1, max(options.outWidth, options.outHeight) / MAX_PIXELS)
        BitmapFactory.decodeFile(file.path, options)
    }?.also { memory.put(url, it) }

    /** The logo as it has been downloaded, for the phone */
    suspend fun file(context: Context, url: String): LogoFile? = read(context, url) { file, options -> LogoFile(file, options.outMimeType) }

    private suspend fun <T> read(context: Context, url: String, decode: (File, BitmapFactory.Options) -> T?): T? {
        failures[url]?.let { if (System.currentTimeMillis() - it < RETRY_DELAY) return null }
        val logo = downloads.withPermit {
            withContext(Dispatchers.IO) {
                download(context, url)?.let { file ->
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.path, options)
                    options.inJustDecodeBounds = false
                    // It can be something else than an image
                    if (options.outMimeType == null) null else decode(file, options)
                }
            }
        }
        if (logo == null) failures[url] = System.currentTimeMillis()
        return logo
    }

    private fun download(context: Context, url: String): File? {
        val folder = File(context.cacheDir, "iptv-logos")
        val file = File(folder, sha1(url))
        if (!file.exists()) try {
            folder.mkdirs()
            IptvDownloader.download(url, file, MAX_FILE_SIZE, UserAgent.current)
        } catch (e: IOException) {
            return null
        }
        return file
    }
}
