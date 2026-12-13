package com.example.meetingtranscript.data.platform

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

class AppUpdateInstaller(private val context: Context) {
    fun pendingCount(): Int = RemoteTranscriptOutbox(context).all().count {
        it.status != com.example.meetingtranscript.domain.SyncStatus.SYNCED
    } + context.getSharedPreferences("transcript_outbox", Context.MODE_PRIVATE).all.size +
        SpeechAudioOutbox(context).all().count { it.status != com.example.meetingtranscript.domain.SpeechUploadStatus.COMPLETED }

    @Suppress("DEPRECATION")
    fun verify(path: String) {
        val apk = checkedFile(path)
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val installed = context.packageManager.getPackageInfo(context.packageName, flags)
        val incoming = context.packageManager.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: error("無法讀取更新 APK，請重新下載。")
        require(incoming.packageName == context.packageName) { "更新套件名稱不符，已停止安裝。" }
        fun version(info: PackageInfo) = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        require(version(incoming) > version(installed)) { "此 APK 並非較新版本。" }
        fun signatures(info: PackageInfo): Set<String> {
            val certificates = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
            return certificates.orEmpty().map { it.toCharsString() }.toSet()
        }
        val expected = signatures(installed)
        require(expected.isNotEmpty() && expected == signatures(incoming)) {
            "更新簽章與目前版本不同，無法覆蓋安裝。若目前是舊 Debug 版，需先改裝固定簽章的 Release 版。"
        }
    }

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun requestPermission() {
        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun install(path: String) {
        verify(path)
        check(canInstall()) { "尚未允許此 App 安裝更新，請完成安裝來源授權。" }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", checkedFile(path))
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun checkedFile(path: String): File {
        val directory = File(context.cacheDir, "updates").canonicalFile
        val file = File(path).canonicalFile
        require(file.parentFile == directory && file.isFile && file.extension == "apk") { "更新檔案已失效，請重新下載。" }
        return file
    }
}
