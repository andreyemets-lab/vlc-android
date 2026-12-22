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

    suspend fun load(context: Context, url: String): Bitmap? {
        cached(url)?.let { return it }
        failures[url]?.let { if (System.currentTimeMillis() - it < RETRY_DELAY) return null }
        val folder = File(context.cacheDir, "iptv-logos")
        val logo = downloads.withPermit { withContext(Dispatchers.IO) { read(folder, url) } }
        if (logo != null) memory.put(url, logo) else failures[url] = System.currentTimeMillis()
        return logo
    }

    private fun read(folder: File, url: String): Bitmap? {
        val file = File(folder, sha1(url))
        if (!file.exists()) try {
            folder.mkdirs()
            IptvDownloader.download(url, file, MAX_FILE_SIZE, UserAgent.current)
        } catch (e: IOException) {
            return null
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        options.inSampleSize = max(1, max(options.outWidth, options.outHeight) / MAX_PIXELS)
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeFile(file.path, options)
    }
}
