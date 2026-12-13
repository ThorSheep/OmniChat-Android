package com.example.meetingtranscript.domain

data class ServerPreset(val name: String, val baseUrl: String)

enum class ServerPresetSource { REMOTE, CACHE, BUNDLED, UNAVAILABLE }

data class ServerPresetSnapshot(
    val entries: List<ServerPreset>,
    val source: ServerPresetSource,
    val notice: String? = null,
)

/** Public form shortcuts only; never updates saved profiles or credentials. */
interface ServerPresetRepository {
    suspend fun local(): ServerPresetSnapshot
    suspend fun refresh(): ServerPresetSnapshot
}
