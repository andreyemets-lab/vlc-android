// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.resources.ACTION_START_SERVER
import org.videolan.resources.util.startRemoteAccess
import org.videolan.tools.KEY_ENABLE_REMOTE_ACCESS
import org.videolan.tools.KEY_REMOTE_ACCESS_LAST_STATE_STOPPED
import org.videolan.tools.Settings
import org.videolan.tools.putSingle
import org.videolan.vlc.gui.BaseActivity
import org.videolan.vlc.remoteaccessserver.R
import org.videolan.vlc.remoteaccessserver.RemoteAccessServer
import org.videolan.vlc.remoteaccessserver.ServerStatus
import org.videolan.vlc.util.UrlUtils
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException

/**
 * Shows the QR code connecting a phone. The remote access is enabled if it isn't already.
 */
class PhonePairActivity : BaseActivity() {

    /** Another phone asking for the usual code mustn't cover this screen */
    override var isOTPActivity = true

    private lateinit var codeView: ImageView
    private lateinit var statusView: TextView
    private lateinit var addressView: TextView

    /** The default one changes the night mode, which restarts the main screen and loses its focus */
    override fun forcedTheme() = R.style.Theme_VLC_Black

    override fun getSnackAnchorView(overAudioPlayer: Boolean): View? = findViewById(android.R.id.content)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.tvfork_pair_activity)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        codeView = findViewById(R.id.tvfork_pair_code)
        statusView = findViewById(R.id.tvfork_pair_status)
        addressView = findViewById(R.id.tvfork_pair_address)

        settings.putSingle(KEY_ENABLE_REMOTE_ACCESS, true)
        settings.putSingle(KEY_REMOTE_ACCESS_LAST_STATE_STOPPED, false)
        Settings.remoteAccessEnabled.postValue(true)
        startRemoteAccess()

        PhonePairing.onPaired = { runOnUiThread { onPhoneConnected() } }
        lifecycleScope.launch {
            // The first creation of the server copies the web interface
            val server = withContext(Dispatchers.IO) { RemoteAccessServer.getInstance(applicationContext) }
            launch { startIfStopped(server) }
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    showCodes(server)
                } finally {
                    PhonePairing.close()
                }
            }
        }
    }

    override fun onDestroy() {
        PhonePairing.onPaired = null
        super.onDestroy()
    }

    /** The service doesn't start the server by itself if it was running with a stopped server */
    private suspend fun startIfStopped(server: RemoteAccessServer) {
        delay(STOPPED_DELAY)
        if (server.serverStatus.value == ServerStatus.STOPPED) sendBroadcast(Intent(ACTION_START_SERVER).setPackage(packageName))
    }

    private suspend fun showCodes(server: RemoteAccessServer) {
        while (true) {
            val status = server.serverStatus.value
            val port = server.getHttpsPort()
            when {
                status == ServerStatus.ERROR -> showStatus(R.string.tvfork_pair_error)
                status != ServerStatus.STARTED || port == null -> showStatus(R.string.tvfork_pair_starting)
                else -> {
                    val address = withContext(Dispatchers.IO) { PhonePairing.chooseAddress(localAddresses()) }
                    if (address == null) showStatus(R.string.tvfork_pair_no_network)
                    else {
                        val url = "https://${address.hostAddress}:$port"
                        val code = "$url/pair?code=${PhonePairing.open()}"
                        codeView.setImageBitmap(withContext(Dispatchers.Default) { UrlUtils.generateQRCode(code, CODE_SIZE) })
                        codeView.visibility = View.VISIBLE
                        addressView.text = getString(R.string.tvfork_pair_address, url)
                        addressView.visibility = View.VISIBLE
                        statusView.setText(R.string.tvfork_pair_waiting)
                        delay(CODE_RENEWAL_DELAY)
                    }
                }
            }
            delay(STATUS_DELAY)
        }
    }

    private fun showStatus(@StringRes text: Int) {
        codeView.visibility = View.INVISIBLE
        addressView.visibility = View.INVISIBLE
        statusView.setText(text)
    }

    private fun onPhoneConnected() {
        if (isFinishing) return
        statusView.setText(R.string.tvfork_phone_connected)
        statusView.postDelayed({ finish() }, CONNECTED_DELAY)
    }

    private fun localAddresses(): List<InetAddress> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
            .flatMap { it.inetAddresses.toList() }
    } catch (e: SocketException) {
        emptyList()
    }

    private companion object {
        const val CODE_SIZE = 720
        const val STATUS_DELAY = 500L
        const val STOPPED_DELAY = 3_000L
        const val CONNECTED_DELAY = 2_500L

        // Shorter than the validity of the code
        const val CODE_RENEWAL_DELAY = 9 * 60_000L
    }
}
