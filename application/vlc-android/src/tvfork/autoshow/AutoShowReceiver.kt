// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.autoshow

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import tvfork.diagnostics.Journal

class AutoShowReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        Journal.add("Received ${intent.action}")
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, ACTION_QUICK_BOOT -> AutoShow.startService(context, open = true)
            Intent.ACTION_MY_PACKAGE_REPLACED -> AutoShow.startService(context)
        }
    }

    private companion object {
        /** Sent instead of BOOT_COMPLETED by some TV boxes with a fast start */
        const val ACTION_QUICK_BOOT = "android.intent.action.QUICKBOOT_POWERON"
    }
}
