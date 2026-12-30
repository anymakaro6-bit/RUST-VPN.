package ru.rustvpn.app

import android.app.Application
import android.os.Build
import android.util.Log
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.SetupOptions
import org.json.JSONObject

class RustVpnApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching {
            val workingDir = getExternalFilesDir(null) ?: filesDir
            workingDir.mkdirs()
            val tempDir = cacheDir.resolve("sing-box").apply { mkdirs() }
            val options = SetupOptions().apply {
                basePath = filesDir.absolutePath
                workingPath = workingDir.absolutePath
                tempPath = tempDir.absolutePath
                fixAndroidStack = true
                commandServerListenPort = 0
                commandServerSecret = ""
                logMaxLines = 2000L
                debug = BuildConfig.DEBUG
            }
            Libbox.setup(options)
            Log.i("RUST VPN", "libbox setup completed; Android ${Build.VERSION.RELEASE}")
        }.onFailure {
            Log.e("RUST VPN", "libbox setup failed", it)
        }
    }
}
