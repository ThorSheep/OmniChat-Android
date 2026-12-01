package com.example.meetingtranscript.domain

import java.util.Locale

data class AppUpdate(val tag: String, val notes: String, val apkUrl: String, val checksumUrl: String, val apkName: String)

/** Launch result only; opening the system installer is not proof of installation. */
enum class UpdateInstallLaunch { PERMISSION_REQUESTED, INSTALLER_OPENED }

interface AppUpdateRepository {
    suspend fun check(automatic: Boolean): AppUpdate?
    suspend fun download(update: AppUpdate, progress: (Int) -> Unit): String
}

/** Numeric comparison avoids treating 0.1.10 as older than 0.1.9. */
object AppUpdateRules {
    fun eligible(current: String, tag: String, draft: Boolean, published: Boolean, assetsReady: Boolean): Boolean =
        !draft && published && assetsReady && tag.startsWith("v") && version(tag) != null && compare(tag, current) > 0

    fun version(tag: String): List<Long>? {
        if (!Regex("^v?[0-9]+\\.[0-9]+\\.[0-9]+$").matches(tag)) return null
        return tag.removePrefix("v").split('.').map { it.toLongOrNull() ?: return null }
    }

    fun compare(left: String, right: String): Int {
        val a = version(left) ?: error("無法辨識更新版本。")
        val b = version(right) ?: error("無法辨識目前版本。")
        for (index in a.indices) { val result = a[index].compareTo(b[index]); if (result != 0) return result }
        return 0
    }

    fun checksum(text: String, apkName: String): String {
        val matches = text.lineSequence().mapNotNull { line ->
            Regex("^([a-fA-F0-9]{64})\\s+\\*?(.+)$").matchEntire(line.trim())
        }.filter { it.groupValues[2] == apkName }.toList()
        require(matches.size == 1) { "更新校驗檔不完整，請稍後重試。" }
        return matches.single().groupValues[1].lowercase(Locale.ROOT)
    }
}
