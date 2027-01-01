// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.http

import android.content.Context
import android.util.Log
import org.videolan.resources.R
import java.io.File
import java.io.IOException

/**
 * Certification authorities created after many TVs: their system, which is never updated, doesn't know them. Without them,
 * the servers using their certificates are said to be insecure.
 *
 * They are the ones of Mozilla from 2014, as given by certifi. Android takes them from the resources, see
 * tvfork_network_security.xml, but libVLC only from files.
 */
object Certificates {

    private const val TAG = "TV/Certificates"

    /** To change with the resource: the file is only written once. Its directory must not have anything else */
    private const val FILE_NAME = "2026-11-20.pem"

    /** @return the directory to give to libVLC, null if there isn't any */
    fun directory(context: Context): File? {
        val directory = context.getDir("certificates", Context.MODE_PRIVATE)
        val file = File(directory, FILE_NAME)
        if (file.exists()) return directory
        val temporary = File(context.cacheDir, "certificates.tmp")
        return try {
            context.resources.openRawResource(R.raw.tvfork_certificates).use { input ->
                temporary.outputStream().use { input.copyTo(it) }
            }
            directory.listFiles()?.forEach { it.delete() }
            if (temporary.renameTo(file)) directory else null
        } catch (e: IOException) {
            Log.w(TAG, "Unable to write the certificates", e)
            null
        } finally {
            temporary.delete()
        }
    }
}
