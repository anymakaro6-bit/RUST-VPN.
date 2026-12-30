package ru.rustvpn.app.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.IpPrefix
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import android.util.Log
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterface as BoxNetworkInterface
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification as BoxNotification
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.RoutePrefixIterator
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import java.net.InetSocketAddress
import java.net.InetAddress
import java.net.NetworkInterface as JavaNetworkInterface

class RustVpnService : VpnService(), PlatformInterface, CommandServerHandler {
    companion object {
        const val ACTION_START = "ru.rustvpn.app.action.START"
        const val ACTION_STOP = "ru.rustvpn.app.action.STOP"
        const val EXTRA_CONFIG = "ru.rustvpn.app.extra.CONFIG"
        const val ACTION_STATE_CHANGED = "ru.rustvpn.app.action.STATE_CHANGED"
        const val EXTRA_CONNECTED = "ru.rustvpn.app.extra.CONNECTED"
        const val EXTRA_STATE_MESSAGE = "ru.rustvpn.app.extra.STATE_MESSAGE"
        private const val CHANNEL_ID = "rust_vpn"
        private const val NOTIFICATION_ID = 7101
        private const val TAG = "RustVpnService"
    }

    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private var tunnel: ParcelFileDescriptor? = null
    private var commandServer: CommandServer? = null
    @Volatile private var activeConfig: String? = null
    private var interfaceListener: InterfaceUpdateListener? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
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
                            stopEngine(it.message ?: "Не удалось запустить VPN")
                        }
                }.start()
            }
        }
        return START_NOT_STICKY
    }

    private fun publishState(connected: Boolean, message: String) {
        sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(packageName).apply {
            putExtra(EXTRA_CONNECTED, connected)
            putExtra(EXTRA_STATE_MESSAGE, message)
        })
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
        val server = Libbox.newCommandServer(this, this)
        commandServer = server
        try {
            server.start()
            val override = OverrideOptions().apply {
                autoRedirect = false
                includePackage = StringArrayIterator(emptyList())
                excludePackage = StringArrayIterator(emptyList())
            }
            server.startOrReloadService(config, override)
            activeConfig = config
            Log.i(TAG, "sing-box service started")
            publishState(true, "VPN подключён")
        } catch (error: Throwable) {
            runCatching { server.closeService() }
            runCatching { server.close() }
            commandServer = null
            throw error
        }
    }

    @Synchronized
    private fun stopEngine(message: String = "VPN отключён") {
        if (stopping) return
        stopping = true
        stopInterfaceMonitor()
        activeConfig = null
        val server = commandServer
        commandServer = null
        if (server != null) {
            runCatching { server.closeService() }.onFailure { Log.w(TAG, "closeService failed", it) }
            runCatching { server.close() }.onFailure { Log.w(TAG, "CommandServer close failed", it) }
        }
        runCatching { tunnel?.close() }
        tunnel = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        publishState(false, message)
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

    // PlatformInterface: Android TUN creation and protection of sing-box sockets.
    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        check(protect(fd)) { "Не удалось исключить сокет ядра из VPN-маршрута" }
    }

    override fun openTun(options: TunOptions): Int {
        check(prepare(this) == null) { "VPN permission is missing" }
        val builder = Builder().setSession("RUST VPN").setMtu(options.getMTU())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)

        addPrefixes(options.getInet4Address(), builder, isRoute = false)
        addPrefixes(options.getInet6Address(), builder, isRoute = false)

        if (options.getAutoRoute()) {
            val dnsServers = options.getDNSServerAddress()
            while (dnsServers.hasNext()) builder.addDnsServer(dnsServers.next())

            addPrefixes(options.getInet4RouteRange(), builder, isRoute = true)
            addPrefixes(options.getInet6RouteRange(), builder, isRoute = true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                addExcludedPrefixes(options.getInet4RouteExcludeAddress(), builder)
                addExcludedPrefixes(options.getInet6RouteExcludeAddress(), builder)
            }

            val include = options.getIncludePackage()
            while (include.hasNext()) {
                val packageName = include.next()
                try {
                    builder.addAllowedApplication(packageName)
                } catch (_: PackageManager.NameNotFoundException) {
                    Log.w(TAG, "Package not found for VPN allow-list: $packageName")
                }
            }
            val exclude = options.getExcludePackage()
            while (exclude.hasNext()) {
                val packageName = exclude.next()
                try {
                    builder.addDisallowedApplication(packageName)
                } catch (_: PackageManager.NameNotFoundException) {
                    Log.w(TAG, "Package not found for VPN deny-list: $packageName")
                }
            }
        }

        if (options.isHTTPProxyEnabled() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val bypass = mutableListOf<String>()
            val iterator = options.getHTTPProxyBypassDomain()
            while (iterator.hasNext()) bypass += iterator.next()
            builder.setHttpProxy(
                android.net.ProxyInfo.buildDirectProxy(
                    options.getHTTPProxyServer(),
                    options.getHTTPProxyServerPort(),
                    bypass
                )
            )
        }

        val descriptor = builder.establish() ?: error("Android не создал VPN-интерфейс")
        tunnel?.close()
        tunnel = descriptor
        return descriptor.fd
    }

    private fun addPrefixes(iterator: RoutePrefixIterator, builder: Builder, isRoute: Boolean) {
        while (iterator.hasNext()) {
            val prefix = iterator.next()
            if (isRoute) builder.addRoute(prefix.address(), prefix.prefix())
            else builder.addAddress(prefix.address(), prefix.prefix())
        }
    }

    private fun addExcludedPrefixes(iterator: RoutePrefixIterator, builder: Builder) {
        while (iterator.hasNext()) {
            val prefix = iterator.next()
            builder.excludeRoute(IpPrefix(InetAddress.getByName(prefix.address()), prefix.prefix()))
        }
    }

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int
    ): ConnectionOwner {
        val uid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                connectivity.getConnectionOwnerUid(
                    ipProtocol,
                    InetSocketAddress(sourceAddress, sourcePort),
                    InetSocketAddress(destinationAddress, destinationPort)
                )
            }.getOrDefault(-1)
        } else -1
        val packages = if (uid >= 0) packageManager.getPackagesForUid(uid)?.toList().orEmpty() else emptyList()
        return ConnectionOwner().apply {
            userId = uid
            userName = packages.firstOrNull() ?: ""
            processPath = ""
            setAndroidPackageNames(StringArrayIterator(packages))
        }
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        stopInterfaceMonitor()
        interfaceListener = listener
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = publishDefaultInterface(listener, network)
            override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) =
                publishDefaultInterface(listener, network)
        }
        networkCallback = callback
        connectivity.registerNetworkCallback(request, callback)
        connectivity.allNetworks.firstOrNull { network ->
            connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == false &&
                connectivity.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }?.let { publishDefaultInterface(listener, it) }
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        if (interfaceListener === listener) stopInterfaceMonitor()
    }

    private fun publishDefaultInterface(listener: InterfaceUpdateListener, network: Network) {
        val link = connectivity.getLinkProperties(network) ?: return
        val name = link.interfaceName ?: return
        val index = runCatching { JavaNetworkInterface.getByName(name)?.index ?: 0 }.getOrDefault(0)
        val capabilities = connectivity.getNetworkCapabilities(network)
        val metered = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false
        runCatching { listener.updateDefaultInterface(name, index, metered, false) }
            .onFailure { Log.w(TAG, "Default interface update failed", it) }
    }

    private fun stopInterfaceMonitor() {
        val callback = networkCallback
        networkCallback = null
        interfaceListener = null
        if (callback != null) runCatching { connectivity.unregisterNetworkCallback(callback) }
    }

    override fun getInterfaces(): NetworkInterfaceIterator {
        val linkByName = connectivity.allNetworks.mapNotNull { network ->
            val link = connectivity.getLinkProperties(network) ?: return@mapNotNull null
            val name = link.interfaceName ?: return@mapNotNull null
            name to (link to connectivity.getNetworkCapabilities(network))
        }.toMap()
        val result = mutableListOf<BoxNetworkInterface>()
        val interfaces = runCatching { JavaNetworkInterface.getNetworkInterfaces() }.getOrNull()
            ?: return NetworkInterfaceArrayIterator(emptyList())
        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            val name = iface.name ?: continue
            if (name.startsWith("tun") || iface.isLoopback || !runCatching { iface.isUp }.getOrDefault(false)) continue
            val addresses = iface.interfaceAddresses.mapNotNull { item ->
                val host = item.address.hostAddress?.substringBefore('%') ?: return@mapNotNull null
                "$host/${item.networkPrefixLength}"
            }
            val (link, capabilities) = linkByName[name] ?: (null to null)
            val dnsServers = link?.dnsServers?.mapNotNull { it.hostAddress }.orEmpty()
            val gateways = link?.routes
                ?.filter { it.destination.prefixLength == 0 }
                ?.mapNotNull { it.gateway?.takeUnless { gateway -> gateway.isAnyLocalAddress }?.hostAddress }
                .orEmpty()
            val flags = OsConstants.IFF_UP or OsConstants.IFF_RUNNING or
                (if (runCatching { iface.isPointToPoint }.getOrDefault(false)) OsConstants.IFF_POINTOPOINT else 0) or
                (if (runCatching { iface.supportsMulticast() }.getOrDefault(false)) OsConstants.IFF_MULTICAST else 0)
            val type = when {
                capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> Libbox.InterfaceTypeWIFI
                capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> Libbox.InterfaceTypeCellular
                capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> Libbox.InterfaceTypeEthernet
                else -> Libbox.InterfaceTypeOther
            }
            result += BoxNetworkInterface().apply {
                index = iface.index
                mtu = runCatching { iface.mtu }.getOrDefault(1500)
                this.name = name
                setAddresses(StringArrayIterator(addresses))
                this.flags = flags
                this.type = type
                setDNSServer(StringArrayIterator(dnsServers))
                setGateway(StringArrayIterator(gateways))
                metered = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false
            }
        }
        return NetworkInterfaceArrayIterator(result)
    }

    override fun underNetworkExtension(): Boolean = false
    override fun underAppStore(): Boolean = false
    override fun includeAllNetworks(): Boolean = false
    override fun localDNSTransport(): LocalDNSTransport? = null
    override fun readWIFIState(): WIFIState? = null
    override fun clearDNSCache() {}
    override fun sendNotification(notification: BoxNotification?) {}
    override fun cancelNotification(identifier: String?, typeID: Int) {}
    override fun registerMyInterface(name: String?) {}

    override fun startNeighborMonitor(listener: NeighborUpdateListener?) {}
    override fun closeNeighborMonitor(listener: NeighborUpdateListener?) {}

    override fun usePlatformShell(): Boolean = false
    override fun checkPlatformShell() { error("Platform shell is not available on Android") }
    override fun openShellSession(
        user: PlatformUser?, command: String?, environ: StringIterator?, term: String?, rows: Int, cols: Int
    ): ShellSession = error("Platform shell is not available on Android")
    override fun lookupUser(username: String?): PlatformUser = error("User lookup is not available on Android")
    override fun lookupSFTPServer(): String = error("SFTP is not available on Android")
    override fun readSystemSSHHostKey(): String = error("SSH host key is not available on Android")
    override fun tailscaleHostname(): String = ""

    override fun usePlatformBridge(): Boolean = false
    override fun createBridge(options: BridgeOptions?): BridgeSession = error("Platform bridge is not available")

    // CommandServerHandler callbacks.
    override fun serviceStop() {
        Thread { stopEngine() }.start()
    }
    override fun serviceReload() {
        val config = activeConfig ?: return
        val server = commandServer ?: return
        Thread {
            runCatching {
                val override = OverrideOptions().apply {
                    autoRedirect = false
                    includePackage = StringArrayIterator(emptyList())
                    excludePackage = StringArrayIterator(emptyList())
                }
                server.startOrReloadService(config, override)
            }.onFailure { Log.e(TAG, "sing-box reload failed", it) }
        }.start()
    }
    override fun getSystemProxyStatus(): SystemProxyStatus = SystemProxyStatus().apply {
        available = false
        enabled = false
    }
    override fun setSystemProxyEnabled(enabled: Boolean) {}
    override fun triggerNativeCrash() { Log.e(TAG, "Native crash callback requested") }
    override fun writeDebugMessage(message: String) { Log.d("sing-box", message) }
    override fun connectSSHAgent(): Int = -1

    private class StringArrayIterator(private val values: List<String>) : StringIterator {
        private var index = 0
        override fun len(): Int = values.size
        override fun hasNext(): Boolean = index < values.size
        override fun next(): String = values[index++]
    }

    private class NetworkInterfaceArrayIterator(
        private val values: List<BoxNetworkInterface>
    ) : NetworkInterfaceIterator {
        private var index = 0
        override fun hasNext(): Boolean = index < values.size
        override fun next(): BoxNetworkInterface = values[index++]
    }
}
