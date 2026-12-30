package ru.rustvpn.app.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import io.nekohasekai.libbox.AutoRedirectHandlerRef
import io.nekohasekai.libbox.AutoRedirectSession
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.DNSModeDisabled
import io.nekohasekai.libbox.InterfaceUpdateListenerRef
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListenerRef
import io.nekohasekai.libbox.NetworkInterface
import io.nekohasekai.libbox.Notification as BoxNotification
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import io.nekohasekai.libbox.newCommandServer

class RustVpnService : VpnService(), PlatformInterface, CommandServerHandler {
    companion object {
        const val ACTION_START = "ru.rustvpn.app.action.START"
        const val ACTION_STOP = "ru.rustvpn.app.action.STOP"
        const val EXTRA_CONFIG = "ru.rustvpn.app.extra.CONFIG"
        private const val CHANNEL_ID = "rust_vpn"
        private const val NOTIFICATION_ID = 7101
        private const val TAG = "RustVpnService"
    }

    private var tunnel: ParcelFileDescriptor? = null
    private var commandServer: CommandServer? = null
    @Volatile private var stopping = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopEngine()
            ACTION_START -> {
                val config = intent.getStringExtra(EXTRA_CONFIG)
                if (config.isNullOrBlank()) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                stopping = false
                startForegroundCompat()
                Thread {
                    runCatching { startEngine(config) }
                        .onFailure {
                            Log.e(TAG, "sing-box start failed", it)
                            stopEngine()
                        }
                }.start()
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "RUST VPN", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        startForeground(
            NOTIFICATION_ID,
            builder.setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("RUST VPN")
                .setContentText("Запуск VPN…")
                .setOngoing(true)
                .build()
        )
    }

    private fun startEngine(config: String) {
        check(!stopping) { "VPN service is stopping" }
        check(prepare(this) == null) { "Не получено системное разрешение VPN" }
        val server = newCommandServer(this, this)
        commandServer = server
        try {
            server.start()
            server.startOrReloadService(config, OverrideOptions(false, emptyList(), emptyList()))
            Log.i(TAG, "sing-box service started")
        } catch (error: Throwable) {
            runCatching { server.goClose() }
            commandServer = null
            throw error
        }
    }

    @Synchronized
    private fun stopEngine() {
        stopping = true
        val server = commandServer
        commandServer = null
        if (server != null) {
            runCatching { server.closeService() }.onFailure { Log.w(TAG, "closeService failed", it) }
            runCatching { server.goClose() }.onFailure { Log.w(TAG, "goClose failed", it) }
        }
        runCatching { tunnel?.close() }
        tunnel = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        stopEngine()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopEngine()
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent)

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true
    override fun autoDetectInterfaceControl(fd: Int) {
        check(protect(fd)) { "Не удалось исключить сокет ядра из VPN-маршрута" }
    }

    override fun openTun(options: TunOptions): Int {
        check(prepare(this) == null) { "VPN permission is missing" }
        val builder = Builder().setSession("RUST VPN").setMtu(options.mtu)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        for (address in options.inet4Address) builder.addAddress(address.address, address.prefix)
        for (address in options.inet6Address) builder.addAddress(address.address, address.prefix)
        if (options.autoRoute) {
            if (options.dnsMode != DNSModeDisabled) {
                for (dns in options.dnsServerAddress) builder.addDnsServer(dns)
            }
            for (route in options.inet4RouteRange) builder.addRoute(route.address, route.prefix)
            for (route in options.inet6RouteRange) builder.addRoute(route.address, route.prefix)
        }
        val descriptor = builder.establish() ?: error("Android не создал VPN-интерфейс")
        tunnel?.close()
        tunnel = descriptor
        return descriptor.fd
    }

    override fun findConnectionOwner(
        ipProtocol: Int, sourceAddress: String, sourcePort: Int,
        destinationAddress: String, destinationPort: Int
    ): ConnectionOwner = ConnectionOwner(-1, "", "", emptyList(), emptyList())

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListenerRef?) {}
    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListenerRef?) { listener?.close() }
    override fun getInterfaces(): List<NetworkInterface> = emptyList()
    override fun underNetworkExtension(): Boolean = false
    override fun underAppStore(): Boolean = false
    override fun includeAllNetworks(): Boolean = false
    override fun readWIFIState(): WIFIState = WIFIState("", "")
    override fun clearDNSCache() {}
    override fun localDNSTransport(): LocalDNSTransport? = null
    override fun startNeighborMonitor(listener: NeighborUpdateListenerRef?) {}
    override fun closeNeighborMonitor(listener: NeighborUpdateListenerRef?) { listener?.close() }
    override fun registerMyInterface(name: String) {}

    override fun usePlatformShell(): Boolean = false
    override fun checkPlatformShell() { error("Platform shell is not available") }
    override fun openShellSession(
        user: PlatformUser, command: String, environ: List<String>, term: String, rows: Int, cols: Int
    ): ShellSession = error("Platform shell is not available")
    override fun lookupUser(username: String): PlatformUser = error("User lookup is not available")
    override fun lookupSFTPServer(): String = error("SFTP is not available")
    override fun readSystemSSHHostKey(): String = error("SSH host key is not available")
    override fun deviceHostname(): String = Build.MODEL ?: "Android"

    override fun usePlatformBridge(): Boolean = false
    override fun createBridge(options: BridgeOptions): BridgeSession = error("Platform bridge is not available")
    override fun usePlatformAutoRedirect(): Boolean = false
    override fun createAutoRedirect(options: ByteArray, handler: AutoRedirectHandlerRef?): AutoRedirectSession =
        error("Platform auto-redirect is not available")

    override fun serviceStop() { stopEngine() }
    override fun serviceReload() { Log.w(TAG, "Reload requested without a retained config") }
    override fun getSystemProxyStatus(): SystemProxyStatus = SystemProxyStatus(false, false)
    override fun setSystemProxyEnabled(enabled: Boolean) {}
    override fun triggerNativeCrash() { Log.e(TAG, "Native crash callback requested") }
    override fun writeDebugMessage(message: String) { Log.d("sing-box", message) }
    override fun connectSSHAgent(): Int = -1
    override fun sendNotification(notification: BoxNotification) {
        Log.i(TAG, "Core notification: ${notification.title}")
    }
    override fun cancelNotification(identifier: String, typeID: Int) {}
}
