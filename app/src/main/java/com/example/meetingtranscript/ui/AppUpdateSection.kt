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
    var confirmInstall by remember { mutableStateOf(false) }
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
            else -> {
                if (state.apkPath != null) Button(onClick = { confirmInstall = true }) { Text("安裝更新") }
                else {
                    Button(onClick = { model.check() }) { Text("檢查更新") }
                    if (state.update != null) OutlinedButton(onClick = model::download) { Text("下載更新") }
                }
            }
        }
        state.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
    if (confirmInstall) AlertDialog(onDismissRequest = { confirmInstall = false },
        title = { Text("安裝更新？") }, text = { Text("會先停止收音並確認已保存的待送資料，再開啟 Android 安裝畫面。安裝會中斷目前討論連線，完成後請重新開啟 App。") },
        confirmButton = { TextButton(onClick = { confirmInstall = false; model.install() }) { Text("繼續") } },
        dismissButton = { TextButton(onClick = { confirmInstall = false }) { Text("取消") } })
    if (state.phase == UpdatePhase.CONFIRM_PENDING) AlertDialog(onDismissRequest = model::cancelInstall,
        title = { Text("還有 ${state.pending} 段文字未送出") },
        text = { Text("資料會保留於本機，更新不會清除或更改送出目的地。你也可以先取消，完成送出後再安裝。") },
        confirmButton = { TextButton(onClick = { model.install(allowPending = true) }) { Text("保留並繼續") } },
        dismissButton = { TextButton(onClick = model::cancelInstall) { Text("取消") } })
}

@Composable
fun AppUpdatePrompt(state: AppUpdateState, model: AppUpdateViewModel, allowed: Boolean) {
    if (allowed && state.prompt && state.update != null) AlertDialog(onDismissRequest = model::dismissPrompt,
        title = { Text("發現新版本 ${state.update.tag}") },
        text = { Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
            Text(state.update.notes)
            Text("下載進度與安裝入口位於「我的 → App 更新」。")
        } },
        confirmButton = { TextButton(onClick = model::download) { Text("下載更新") } },
        dismissButton = { TextButton(onClick = model::dismissPrompt) { Text("稍後") } })
}
