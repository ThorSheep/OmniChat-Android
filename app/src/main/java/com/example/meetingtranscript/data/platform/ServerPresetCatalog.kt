package com.example.meetingtranscript.data.platform

import android.content.Context
import org.json.JSONArray

data class ServerPreset(val name: String, val baseUrl: String)

/** Packaged form shortcuts only; loading never changes persisted server identities. */
object ServerPresetCatalog {
    fun load(context: Context): List<ServerPreset> {
        val text = context.applicationContext.assets.open("server_presets.json")
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val entries = JSONArray(text)
        return (0 until entries.length()).map { index ->
            val item = entries.getJSONObject(index)
            val name = item.getString("name").trim()
            require(name.isNotBlank()) { "Server preset name must not be blank" }
            ServerPreset(name, normalizeServerUrl(item.getString("baseUrl")))
        }
    }
}
