package ru.rustvpn.app

import android.app.Application
import android.os.Build
import android.util.Log
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.setup
import org.json.JSONObject

class RustVpnApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching {
            val workingDir = getExternalFilesDir(null) ?: filesDir
            workingDir.mkdirs()
            setup(
                SetupOptions(
                    basePath = filesDir.absolutePath,
                    workingPath = workingDir.absolutePath,
                    tempPath = cacheDir.absolutePath,
                    fixAndroidStack = false,
                    commandServerListenPort = 0,
                    commandServerSecret = "",
                    logMaxLines = 2000,
                    debug = BuildConfig.DEBUG,
                    crashReportSource = "RUST VPN",
                    appVersion = BuildConfig.VERSION_CODE.toString(),
                    appMarketingVersion = BuildConfig.VERSION_NAME,
                    oomKillerEnabled = false,
                    oomKillerDisabled = false,
                    oomMemoryLimit = 0L,
                    powerReportEnabled = false,
                    platformMetadata = JSONObject().apply {
                        put("os", "Android ${Build.VERSION.RELEASE}")
                        put("sdk", Build.VERSION.SDK_INT)
                        put("manufacturer", Build.MANUFACTURER)
                        put("model", Build.MODEL)
                    }.toString()
                )
            )
            Log.i("RUST VPN", "libbox setup completed")
        }.onFailure {
            Log.e("RUST VPN", "libbox setup failed", it)
        }
    }
}
