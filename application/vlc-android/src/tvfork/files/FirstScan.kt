// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.files

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.resources.AndroidDevices
import org.videolan.tools.AppScope
import org.videolan.tools.Settings
import org.videolan.tools.putSingle
import org.videolan.vlc.gui.helpers.MedialibraryUtils
import org.videolan.vlc.util.Permissions
import tvfork.diagnostics.Journal

/**
 * Looks for the videos and the music of the TV once the application can read them.
 *
 * VLC does it when it's opened for the first time, after having asked for the permission. Here it's asked later, by the
 * tabs which show the files, or never.
 */
object FirstScan {

    private const val KEY_DONE = "tvfork_storage_scanned"

    fun startIfAllowed(context: Context) {
        val settings = Settings.getInstance(context)
        // It has changed if the user comes back from the settings of Android
        if (!Permissions.canReadStorage(context, skipCache = true) || settings.getBoolean(KEY_DONE, false)) return
        // When it has just been opened, the library isn't there yet: it's for the next time
        val library = Medialibrary.getInstance()
        if (!library.isStarted) return
        settings.putSingle(KEY_DONE, true)
        Journal.add("Looking for the files of the TV")
        val storage = AndroidDevices.EXTERNAL_PUBLIC_DIRECTORY
        AppScope.launch(Dispatchers.IO) {
            // The sounds of the system and the files of the other applications
            Medialibrary.getBanList().forEach { library.banFolder(storage + it) }
            MedialibraryUtils.addDir(storage, context.applicationContext)
        }
    }
}
