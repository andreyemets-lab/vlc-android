// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.getSystemService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.videolan.resources.AppContextProvider
import org.videolan.tools.getContextWithLocale
import org.videolan.tools.isAppStarted
import org.videolan.vlc.remoteaccessserver.R
import tvfork.autoshow.AutoShow

/**
 * Asks on the TV if a device can be connected. It's shown over what is on the screen, which goes on behind it.
 */
class DeviceRequestActivity : AppCompatActivity() {

    private lateinit var deviceView: TextView
    private lateinit var allowButton: View
    private var number = 0
    private var askedAt = 0L
    private var shownAt = 0L
    private var closing: Job? = null

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(newBase?.getContextWithLocale(AppContextProvider.locale))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.tvfork_device_request)
        deviceView = findViewById(R.id.tvfork_request_device)
        allowButton = findViewById(R.id.tvfork_request_allow)
        allowButton.setOnClickListener { answer(true) }
        findViewById<View>(R.id.tvfork_request_refuse).setOnClickListener { answer(false) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = answer(false)
        })
        show(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        show(intent)
    }

    override fun onStart() {
        super.onStart()
        shownAt = SystemClock.uptimeMillis()
    }

    override fun onStop() {
        super.onStop()
        // Android starts then stops this screen when the screensaver of the TV is still closing, and shows it again after that
        if (!isChangingConfigurations && SystemClock.uptimeMillis() > askedAt + SCREENSAVER_DELAY) finish()
    }

    private fun show(intent: Intent) {
        number = intent.getIntExtra(EXTRA_NUMBER, 0)
        deviceView.text = getString(R.string.tvfork_request_device, intent.getStringExtra(EXTRA_DEVICE), intent.getStringExtra(EXTRA_ADDRESS))
        allowButton.requestFocus()
        askedAt = SystemClock.uptimeMillis()
        shownAt = askedAt
        closing?.cancel()
        closing = lifecycleScope.launch {
            while (DeviceRequests.isWaiting(number)) delay(CHECK_DELAY)
            finish()
        }
    }

    private fun answer(isAccepted: Boolean) {
        DeviceRequests.answer(number, isAccepted)
        finish()
    }

    /** A key meant for the previous screen must not accept a device */
    override fun dispatchKeyEvent(event: KeyEvent) = event.downTime < shownAt + KEYS_DELAY || super.dispatchKeyEvent(event)

    companion object {
        private const val EXTRA_NUMBER = "number"
        private const val EXTRA_DEVICE = "device"
        private const val EXTRA_ADDRESS = "address"
        private const val KEYS_DELAY = 700L
        private const val CHECK_DELAY = 500L
        private const val SCREENSAVER_DELAY = 3_000L

        /** @return false if nobody would see the question: the TV is off, or Android doesn't let the application open by itself */
        fun canBeShown(context: Context) =
            context.getSystemService<PowerManager>()?.isInteractive == true && (isAppStarted() || AutoShow.canOpenByItself(context))

        fun show(context: Context, question: DeviceRequests.Question) {
            AutoShow.leaveScreensaver(context)
            context.startActivity(
                Intent(context, DeviceRequestActivity::class.java)
                    .putExtra(EXTRA_NUMBER, question.number)
                    .putExtra(EXTRA_DEVICE, question.device)
                    .putExtra(EXTRA_ADDRESS, question.address)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
