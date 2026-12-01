package com.example.meetingtranscript.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.meetingtranscript.BuildConfig
import com.example.meetingtranscript.presentation.AppUpdateState
import com.example.meetingtranscript.presentation.AppUpdateViewModel
import com.example.meetingtranscript.presentation.UpdatePhase

@Composable
fun AppUpdateSection(state: AppUpdateState, model: AppUpdateViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("App 更新", style = MaterialTheme.typography.titleLarge)
        Text("OmniChat ${BuildConfig.VERSION_NAME}" + if (BuildConfig.DEBUG) " · 開發版" else "")
        Text("更新來源：GitHub · 包含測試版", style = MaterialTheme.typography.bodySmall)
        state.update?.let { update ->
            Text("可用版本 ${update.tag}", color = MaterialTheme.colorScheme.primary)
            Text(update.notes.take(2000), modifier = Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState()))
        }
        when (state.phase) {
            UpdatePhase.CHECKING -> Text("正在檢查更新…")
            UpdatePhase.DOWNLOADING -> {
                if (state.progress < 0) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth())
                Text(if (state.progress < 0) "下載中…" else "下載中 ${state.progress}%")
                TextButton(onClick = model::cancelDownload) { Text("取消下載") }
            }
            UpdatePhase.PREPARING_INSTALL -> Text("正在停止收音並確認待送資料…")
            UpdatePhase.CONFIRM_PENDING -> Text("請確認保留待送資料後繼續。")
            UpdatePhase.WAITING_FOREGROUND -> Text("更新已下載，返回 App 後會繼續安裝。")
            UpdatePhase.WAITING_PERMISSION -> Text("請完成安裝來源授權，返回 App 後會自動繼續。")
            UpdatePhase.INSTALLER_OPEN -> Text("請在 Android 安裝畫面確認；開啟畫面不代表安裝成功。")
            else -> {
                if (state.apkPath != null) Button(onClick = { model.install() }) { Text("重試安裝") }
                else {
                    Button(onClick = { model.check() }) { Text("檢查更新") }
                    if (state.update != null) OutlinedButton(onClick = model::download) { Text("下載並安裝") }
                }
            }
        }
        state.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
fun AppUpdatePrompt(state: AppUpdateState, model: AppUpdateViewModel, allowed: Boolean) {
    if (!allowed) return
    if (state.phase == UpdatePhase.CONFIRM_PENDING) {
        AlertDialog(onDismissRequest = model::cancelInstall,
            title = { Text("還有 ${state.pending} 段文字未送出") },
            text = { Text("資料會保留於本機，更新不會清除或更改送出目的地。你也可以先取消，完成送出後再安裝。") },
            confirmButton = { TextButton(onClick = { model.install(allowPending = true) }) { Text("保留並繼續") } },
            dismissButton = { TextButton(onClick = model::cancelInstall) { Text("取消") } })
        return
    }
    if (state.phase == UpdatePhase.PREPARING_INSTALL) {
        AlertDialog(onDismissRequest = {}, title = { Text("準備安裝更新") },
            text = { Text("正在停止收音並確認已保存的待送資料…") }, confirmButton = {})
        return
    }
    if (state.phase == UpdatePhase.DOWNLOADING && state.prompt) {
        AlertDialog(onDismissRequest = model::dismissPrompt, title = { Text("下載更新") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state.progress < 0) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth())
                Text(if (state.progress < 0) "正在下載…" else "已下載 ${state.progress}%")
                Text("完成驗證後會接續安裝，Android 仍會要求確認。")
            } },
            confirmButton = { TextButton(onClick = model::dismissPrompt) { Text("收起進度") } },
            dismissButton = { TextButton(onClick = model::cancelDownload) { Text("取消下載") } })
        return
    }
    if (state.phase == UpdatePhase.DOWNLOADED && state.prompt) {
        AlertDialog(onDismissRequest = model::dismissPrompt, title = { Text("更新尚未完成") },
            text = { Text(state.message ?: "可重新嘗試安裝，或稍後在「我的 → App 更新」繼續。") },
            confirmButton = { TextButton(onClick = { model.install() }) { Text("重試安裝") } },
            dismissButton = { TextButton(onClick = model::dismissPrompt) { Text("稍後") } })
        return
    }
    if (state.phase == UpdatePhase.AVAILABLE && state.prompt && state.update != null) AlertDialog(onDismissRequest = model::dismissPrompt,
        title = { Text("發現新版本 ${state.update.tag}") },
        text = { Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
            Text(state.update.notes)
            state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Text("下載完成後會停止收音、確認待送文字並開啟 Android 安裝畫面；若在背景，返回 App 後會繼續。")
        } },
        confirmButton = { TextButton(onClick = model::download) { Text("下載並安裝") } },
        dismissButton = { TextButton(onClick = model::dismissPrompt) { Text("稍後") } })
}
