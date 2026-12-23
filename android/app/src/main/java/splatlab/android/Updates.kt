package splatlab.android

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.*
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

private const val repo = "jazzonaut/splatlab"
private const val maxBytes = 256L * 1024 * 1024
internal data class Release(val code: Int, val url: String, val size: Long, val digest: String)

internal fun parseRelease(json: JSONObject): Release {
    require(!json.optBoolean("draft") && !json.optBoolean("prerelease"))
    val assets = json.getJSONArray("assets")
    val pattern = Regex("splatlab-([1-9][0-9]*)[.]apk")
    return (0 until assets.length()).mapNotNull { i ->
        val item = assets.getJSONObject(i)
        val name = item.getString("name")
        val code = pattern.matchEntire(name)?.groupValues?.get(1)?.toInt() ?: return@mapNotNull null
        val url = item.getString("browser_download_url")
        val digest = item.getString("digest")
        val size = item.getLong("size")
        require(url.startsWith("https://github.com/$repo/releases/download/") && url.endsWith("/$name"))
        require(size in 1..maxBytes && digest.matches(Regex("sha256:[a-f0-9]{64}")))
        Release(code,url,size,digest)
    }.maxByOrNull { it.code } ?: error("No mobile asset")
}

private fun <T> request(address: String, read: (HttpsURLConnection) -> T): T {
    var url = URL(address)
    repeat(5) {
        require(url.protocol == "https" && url.host in setOf("api.github.com","github.com",
            "release-assets.githubusercontent.com","objects.githubusercontent.com"))
        val connection = url.openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            connection.setRequestProperty("User-Agent","SplatLab/${BuildConfig.VERSION_NAME}")
            when (connection.responseCode) {
                301,302,303,307,308 -> url = URL(url,connection.getHeaderField("Location"))
                200,404 -> return read(connection)
                else -> throw IOException()
            }
        } finally { connection.disconnect() }
    }
    throw IOException()
}

@Suppress("DEPRECATION")
internal fun verifyPackage(pm: PackageManager, packageName: String, file: File, code: Int) {
    val modern = Build.VERSION.SDK_INT >= 28
    val flags = if (modern) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    fun PackageInfo.signers() = (if (modern) signingInfo?.apkContentsSigners else signatures).orEmpty().toSet()
    fun PackageInfo.code() = if (modern) longVersionCode else versionCode.toLong()
    val installed = pm.getPackageInfo(packageName, flags)
    val next = requireNotNull(pm.getPackageArchiveInfo(file.path, flags))
    require(next.packageName == packageName && next.code() == code.toLong() && next.code() > installed.code())
    require(next.signers().isNotEmpty() && next.signers() == installed.signers())
}

internal fun copyVerified(input: java.io.InputStream, file: File, release: Release, progress: (Int) -> Unit) {
    val hash = MessageDigest.getInstance("SHA-256")
    file.outputStream().buffered().use { out ->
        val buffer = ByteArray(65536)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= release.size)
            hash.update(buffer,0,count)
            out.write(buffer,0,count)
            progress((100 * total / release.size).toInt())
        }
        require(total == release.size && "sha256:" + hash.digest().toHexString() == release.digest)
    }
}

internal class Updates(private val app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("updates",0)
    private val folder = app.cacheDir.resolve("updates")
    private val apk = folder.resolve("update.apk")
    var daily by mutableStateOf(prefs.getBoolean("daily",false))
        private set
    var status by mutableStateOf("Check GitHub for a newer mobile build.")
        private set
    var busy by mutableStateOf(false)
        private set
    var release by mutableStateOf<Release?>(null)
        private set
    var ready by mutableStateOf(false)
        private set

    init {
        if (daily && System.currentTimeMillis() - prefs.getLong("checked",0) >= 86400000L) checkLatest()
    }

    fun toggleDaily(value: Boolean) {
        daily = value
        prefs.edit { putBoolean("daily",value) }
        if (value) checkLatest()
    }

    fun checkLatest() {
        if (busy) return
        busy = true
        status = "Checking GitHub…"
        prefs.edit { putLong("checked",System.currentTimeMillis()) }
        viewModelScope.launch {
            try {
                val latest = withContext(Dispatchers.IO) {
                    request("https://api.github.com/repos/$repo/releases/latest") { c ->
                        if (c.responseCode == 404) null else
                            c.inputStream.bufferedReader().use { parseRelease(JSONObject(it.readText())) }
                    }
                }
                release = latest?.takeIf { it.code > BuildConfig.VERSION_CODE }
                ready = false
                status = when {
                    latest == null -> "No release published yet."
                    release == null -> "You’re up to date."
                    BuildConfig.DEBUG -> "Build ${latest.code} is available for the mobile app. This is a development build."
                    else -> "Build ${latest.code} is available · ${(latest.size+1048575)/1048576} MB"
                }
            } catch (_: IOException) {
                status = "Couldn’t reach GitHub. Try again later."
            } catch (_: Exception) {
                status = "No verifiable mobile APK in this release."
            } finally { busy = false }
        }
    }

    fun download() {
        val target = release ?: return
        if (busy || BuildConfig.DEBUG) return
        busy = true
        ready = false
        status = "Downloading…"
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    folder.mkdirs()
                    val temp = folder.resolve("pending.apk")
                    try {
                        request(target.url) { c ->
                            if (c.responseCode != 200) throw IOException()
                            c.inputStream.use { input ->
                                copyVerified(input,temp,target) { n -> status = "Downloading · $n%" }
                            }
                        }
                        status = "Verifying signature…"
                        verifyPackage(app.packageManager,app.packageName,temp,target.code)
                        check(temp.renameTo(apk))
                    } finally { temp.delete() }
                }
                ready = true
                status = "Build ${target.code} verified. Android will ask for confirmation."
            } catch (_: IOException) {
                status = "Download failed. Check your connection and free space."
            } catch (_: Exception) {
                status = "Couldn’t verify this update. Installation blocked."
            } finally { busy = false }
        }
    }

    fun install(activity: Activity) {
        if (!ready || busy) return
        try {
            if (!apk.isFile) {
                ready = false
                status = "Download expired. Please download again."
            } else if (!app.packageManager.canRequestPackageInstalls()) {
                status = "Allow installs from SplatLab, then return and tap Install update."
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:${app.packageName}")))
            } else {
                val uri = FileProvider.getUriForFile(app,"${app.packageName}.updates",apk)
                activity.startActivity(Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri,"application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        } catch (_: RuntimeException) {
            status = "Android couldn’t open the installer. Check your device settings."
        }
    }
}
