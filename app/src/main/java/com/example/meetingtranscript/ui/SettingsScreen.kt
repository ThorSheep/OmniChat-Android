package com.example.meetingtranscript.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.meetingtranscript.data.platform.ThemeMode
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.example.meetingtranscript.presentation.AccountUiState
import com.example.meetingtranscript.presentation.AccountViewModel
import com.example.meetingtranscript.domain.CaptureMode

@Composable
fun SettingsScreen(mode: ThemeMode, onModeChange: (ThemeMode) -> Unit, retry: () -> Unit,
    accountState: AccountUiState, accountModel: AccountViewModel,
    updateState: com.example.meetingtranscript.presentation.AppUpdateState,
    updateModel: com.example.meetingtranscript.presentation.AppUpdateViewModel,
    captureMode: CaptureMode, onCaptureModeChange: (CaptureMode) -> Unit, canChangeCapture: Boolean, captureMessage: String?) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("使用者設定", style = MaterialTheme.typography.headlineMedium)
        ServerAccountSection(accountState, accountModel)
        HorizontalDivider(Modifier.padding(top = 20.dp, bottom = 12.dp))
        Text("收音設定", style = MaterialTheme.typography.titleLarge)
        CaptureMode.entries.forEach { item ->
            TextButton(enabled = canChangeCapture, onClick = { onCaptureModeChange(item) }) {
                RadioButton(selected = captureMode == item, onClick = null, enabled = canChangeCapture)
                Text(if (item == CaptureMode.SYSTEM) "系統語音辨識" else "錄音上傳辨識", Modifier.padding(start = 8.dp))
            }
        }
        Text(if (captureMode == CaptureMode.SPEECH_UPLOAD)
            "正式討論室會將分段錄音送到所選伺服器及其辨識服務；離線錄音保存在本機，辨識成功後清除音檔。不是只收本人的聲音。"
            else "使用手機系統辨識後送出文字；舊測試討論室一律使用此模式。", style = MaterialTheme.typography.bodySmall)
        if (!canChangeCapture) Text("請先停止收音，再切換模式。", style = MaterialTheme.typography.bodySmall)
        captureMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        HorizontalDivider(Modifier.padding(top = 20.dp, bottom = 12.dp))
        Text("外觀", style = MaterialTheme.typography.titleLarge)
        ThemeMode.entries.forEach { item ->
            TextButton(onClick = { onModeChange(item) }) {
                RadioButton(selected = mode == item, onClick = null)
                Text(when (item) { ThemeMode.SYSTEM -> "跟隨系統"; ThemeMode.LIGHT -> "淺色模式"; ThemeMode.DARK -> "深色模式" }, modifier = Modifier.padding(start = 8.dp))
            }
        }
        Button(retry) { Text("重試待上傳資料") }
        HorizontalDivider(Modifier.padding(top = 20.dp, bottom = 12.dp))
        AppUpdateSection(updateState, updateModel)
    }
}
