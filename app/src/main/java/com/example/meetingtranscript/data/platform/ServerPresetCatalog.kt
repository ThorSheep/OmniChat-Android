package com.example.meetingtranscript.data.platform

import android.content.Context
import com.example.meetingtranscript.domain.ServerPreset
import com.example.meetingtranscript.domain.ServerPresetRepository
import com.example.meetingtranscript.domain.ServerPresetSnapshot
import com.example.meetingtranscript.domain.ServerPresetSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Fetches a fixed public source without any OmniChat headers or credentials. */
class ServerPresetCatalog internal constructor(
    private val readBundled: () -> String,
    private val readCache: () -> String?,
    private val writeCache: (String) -> Boolean,
    private val fetchRemote: suspend () -> String,
    private val parse: (String) -> List<ServerPreset> = ::parsePresets,
    private val diagnostic: (String) -> Unit = {},
) : ServerPresetRepository {
    constructor(context: Context) : this(
        readBundled = { context.applicationContext.assets.open("server_presets.json").bufferedReader(Charsets.UTF_8).use { it.readText() } },
        readCache = { context.applicationContext.getSharedPreferences("server_presets", Context.MODE_PRIVATE).getString("validated_json", null) },
        writeCache = { raw -> context.applicationContext.getSharedPreferences("server_presets", Context.MODE_PRIVATE)
            .edit().putString("validated_json", raw).commit() },
        fetchRemote = { downloadPresets() },
        diagnostic = { code -> android.util.Log.w("ServerPresets", code) },
    )

    override suspend fun local(): ServerPresetSnapshot = withContext(Dispatchers.IO) { fallback() }

    override suspend fun refresh(): ServerPresetSnapshot = withContext(Dispatchers.IO) {
        val raw: String
        val entries: List<ServerPreset>
        try {
            raw = fetchRemote()
            entries = parse(raw)
            currentCoroutineContext().ensureActive()
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) {
            diagnostic("remote_unavailable_or_invalid")
            val local = fallback()
            return@withContext local.copy(notice = listOfNotNull(
                "無法更新預設清單，暫用可用的備用資料；仍可手動輸入。", local.notice).joinToString("\n"))
        }
        val saved = try { writeCache(raw) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { false }
        if (!saved) diagnostic("cache_write_failed")
        ServerPresetSnapshot(entries, ServerPresetSource.REMOTE,
            if (saved) null else "清單已更新，但無法保存快取；下次離線時可能使用舊清單。")
    }

    private fun fallback(): ServerPresetSnapshot {
        try {
            readCache()?.let { return ServerPresetSnapshot(parse(it), ServerPresetSource.CACHE) }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { diagnostic("cache_unavailable_or_invalid") }
        return try { ServerPresetSnapshot(parse(readBundled()), ServerPresetSource.BUNDLED) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) {
            diagnostic("bundled_unavailable_or_invalid")
            ServerPresetSnapshot(emptyList(), ServerPresetSource.UNAVAILABLE, "沒有可用的備用清單，請手動輸入名稱與 API 網址。")
        }
    }

    companion object {
        const val SOURCE_URL = "https://raw.githubusercontent.com/ThorSheep/OmniChat-Android/main/app/src/main/assets/server_presets.json"
        private const val MAX_BYTES = 65_536

        private fun parsePresets(raw: String): List<ServerPreset> {
            require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
            val array = JSONArray(raw)
            require(array.length() <= 100)
            return (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                val name = requireNotNull(item.get("name") as? String).trim()
                val url = requireNotNull(item.get("baseUrl") as? String)
                require(name.isNotBlank())
                ServerPreset(name, normalizeServerUrl(url))
            }
        }

        private suspend fun downloadPresets(): String {
            val connection = URL(SOURCE_URL).openConnection() as HttpsURLConnection
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cache-Control", "no-cache")
            return try {
                check(connection.responseCode == 200)
                require(connection.contentLengthLong <= MAX_BYTES)
                connection.inputStream.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(4096)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(output.size() + count <= MAX_BYTES)
                        output.write(buffer, 0, count)
                    }
                    output.toString(Charsets.UTF_8.name())
                }
            } finally { connection.disconnect() }
        }
    }
}
