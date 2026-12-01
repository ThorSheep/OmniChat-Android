package com.example.meetingtranscript.data.platform

import android.content.Context
import com.example.meetingtranscript.BuildConfig
import com.example.meetingtranscript.domain.AppUpdate
import com.example.meetingtranscript.domain.AppUpdateRepository
import com.example.meetingtranscript.domain.AppUpdateRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest

/** Public GitHub requests never carry OmniChat credentials. */
class GitHubAppUpdateRepository(context: Context) : AppUpdateRepository {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences("app_updates", Context.MODE_PRIVATE)
    private val installer = AppUpdateInstaller(app)

    override suspend fun check(automatic: Boolean): AppUpdate? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val elapsed = now - preferences.getLong("last_check", 0)
        if (automatic && elapsed in 0L until 86_400_000L) return@withContext null
        preferences.edit().putLong("last_check", now).apply()
        val candidates = mutableListOf<AppUpdate>()
        // Follow pages so an old release being edited cannot hide a newer version.
        for (page in 1..10) {
            val json = JSONArray(readText("https://api.github.com/repos/ThorSheep/OmniChat-Android/releases?per_page=100&page=$page", 4_000_000))
            for (index in 0 until json.length()) {
                val release = json.getJSONObject(index)
                val tag = release.optString("tag_name")
                if (!AppUpdateRules.eligible(BuildConfig.VERSION_NAME, tag, release.optBoolean("draft"),
                    !release.isNull("published_at"), true)) continue
                val apkName = "OmniChat-$tag-release.apk"
                val assets = release.optJSONArray("assets") ?: continue
                fun asset(name: String): String? = (0 until assets.length()).map { assets.getJSONObject(it) }
                    .singleOrNull { it.optString("name") == name && it.optString("state") == "uploaded" && it.optLong("size") > 0 }
                    ?.optString("browser_download_url")?.takeIf { validAsset(it, tag, name) }
                val apk = asset(apkName) ?: continue
                val checksum = asset("SHA256SUMS.txt") ?: continue
                candidates += AppUpdate(tag, release.optString("body").take(12_000), apk, checksum, apkName)
            }
            if (json.length() < 100) break
            check(page < 10) { "更新列表過長，請至 GitHub 查看。" }
        }
        candidates.maxWithOrNull(Comparator { a, b -> AppUpdateRules.compare(a.tag, b.tag) })
    }

    override suspend fun download(update: AppUpdate, progress: (Int) -> Unit): String = withContext(Dispatchers.IO) {
        require(Regex("^v[0-9]+\\.[0-9]+\\.[0-9]+$").matches(update.tag)) { "更新版本格式錯誤。" }
        require(update.apkName == "OmniChat-${update.tag}-release.apk" && validAsset(update.apkUrl, update.tag, update.apkName)
            && validAsset(update.checksumUrl, update.tag, "SHA256SUMS.txt")) { "更新來源不正確。" }
        val expected = AppUpdateRules.checksum(readText(update.checksumUrl, 16_384), update.apkName)
        val directory = File(app.cacheDir, "updates").apply { check(mkdirs() || isDirectory) { "無法建立更新目錄。" } }
        val temporary = File(directory, "${update.tag}.part")
        val apk = File(directory, update.apkName)
        var success = false
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val connection = connect(update.apkUrl)
            try {
                val size = connection.contentLengthLong
                require(size <= MAX_APK_BYTES) { "更新檔案過大。" }
                connection.inputStream.use { input -> temporary.outputStream().use { output ->
                    val buffer = ByteArray(32_768)
                    var total = 0L
                    var previous = -1
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count == -1) break
                        total += count
                        require(total <= MAX_APK_BYTES) { "更新檔案過大。" }
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        val percent = if (size > 0) ((total * 100) / size).toInt().coerceIn(0, 100) else -1
                        if (percent != previous) { progress(percent); previous = percent }
                    }
                    require(total > 0 && (size <= 0 || total == size)) { "更新下載不完整，請重試。" }
                } }
            } finally { connection.disconnect() }
            val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            require(actual == expected) { "更新校驗失敗，請重新下載。" }
            check(!apk.exists() || apk.delete()) { "無法替換更新檔案。" }
            check(temporary.renameTo(apk)) { "無法保存更新檔案。" }
            installer.verify(apk.absolutePath)
            success = true
            apk.absolutePath
        } finally {
            temporary.delete()
            if (!success) apk.delete()
        }
    }

    private fun validAsset(url: String, tag: String, name: String): Boolean =
        url == "https://github.com/ThorSheep/OmniChat-Android/releases/download/$tag/$name"

    private suspend fun readText(url: String, limit: Int): String {
        val connection = connect(url)
        return try {
            connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count == -1) break
                    require(output.size() + count <= limit) { "更新資訊超過大小限制。" }
                    output.write(buffer, 0, count)
                }
                output.toString("UTF-8")
            }
        } finally { connection.disconnect() }
    }

    private fun connect(initialUrl: String): HttpURLConnection {
        var url = initialUrl
        repeat(6) {
            val uri = URI(url)
            val host = uri.host.orEmpty()
            require(uri.scheme == "https" && uri.userInfo == null && (uri.port == -1 || uri.port == 443) &&
                (host == "api.github.com" || host == "github.com" || host.endsWith(".githubusercontent.com"))) { "更新連線來源不正確。" }
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("User-Agent", "OmniChat-Android/${BuildConfig.VERSION_NAME}")
                connection.setRequestProperty("Accept", if (host == "api.github.com") "application/vnd.github+json" else "application/octet-stream")
                val status = connection.responseCode
                if (status in listOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location") ?: error("更新下載轉址失敗。")
                    url = uri.resolve(location).toString()
                    connection.disconnect()
                } else {
                    check(status == 200) { if (status == 403 || status == 429) "GitHub 暫時限制請求，請稍後再試。" else "無法取得更新（HTTP $status）。" }
                    return connection
                }
            } catch (error: Exception) { connection.disconnect(); throw error }
        }
        error("更新下載轉址過多。")
    }

    companion object { private const val MAX_APK_BYTES = 200L * 1024 * 1024 }
}
