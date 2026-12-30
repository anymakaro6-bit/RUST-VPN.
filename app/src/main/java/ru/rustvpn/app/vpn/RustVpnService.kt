package ru.rustvpn.app.vpn

import android.net.VpnService
import android.content.Intent
import android.os.ParcelFileDescriptor

/**
 * Android VPN entry point.
 * The service intentionally does not establish a tunnel until the sing-box
 * backend is integrated and its lifecycle is implemented.
 */
class RustVpnService : VpnService() {
    private var tunnel: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // No fake connection: do not report VPN as connected without a real backend.
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        tunnel?.close()
        tunnel = null
        super.onDestroy()
    }
}
