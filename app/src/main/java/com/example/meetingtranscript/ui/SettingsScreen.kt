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
import com.example.meetingtranscript.domain.AudioThreshold
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Slider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(mode: ThemeMode, onModeChange: (ThemeMode) -> Unit, retry: () -> Unit,
    accountState: AccountUiState, accountModel: AccountViewModel,
    updateState: com.example.meetingtranscript.presentation.AppUpdateState,
    updateModel: com.example.meetingtranscript.presentation.AppUpdateViewModel,
    captureMode: CaptureMode, onCaptureModeChange: (CaptureMode) -> Unit, canChangeCapture: Boolean, captureMessage: String?,
    thresholdDb: Float, audioLevel: Float, metering: Boolean,
    onThresholdChange: (Float) -> Unit, onThresholdFinished: () -> Unit, onThresholdReset: () -> Unit) {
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
        if (captureMode == CaptureMode.SPEECH_UPLOAD) AudioThresholdSettings(
            thresholdDb, audioLevel, metering, onThresholdChange, onThresholdFinished, onThresholdReset)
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

/** Shared by settings and the scrollable discussion body; never starts the microphone. */
@Composable
fun AudioThresholdSettings(thresholdDb: Float, audioLevel: Float, metering: Boolean,
    onChange: (Float) -> Unit, onFinished: () -> Unit, onReset: () -> Unit) {
    val db = AudioThreshold.normalized(thresholdDb)
    val levelDb = AudioThreshold.levelDb(audioLevel)
    val triggered = metering && audioLevel > 0f && levelDb >= db
    val background = MaterialTheme.colorScheme.surfaceVariant
    val fill = if (triggered) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    val marker = MaterialTheme.colorScheme.onSurface
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("音量門檻 ${db.roundToInt()} dBFS", style = MaterialTheme.typography.titleSmall)
        Text(if (!metering) "尚未收音；調整設定不會啟動麥克風。"
            else "目前音量 ${levelDb.roundToInt()} dBFS · ${if (triggered) "超過門檻" else "低於門檻"}",
            style = MaterialTheme.typography.bodySmall)
        Canvas(Modifier.fillMaxWidth().height(16.dp).semantics { contentDescription = "即時音量條與門檻標記" }) {
            drawRect(background)
            val span = AudioThreshold.MAX_DB - AudioThreshold.MIN_DB
            val fraction = if (metering) ((levelDb - AudioThreshold.MIN_DB) / span).coerceIn(0f, 1f) else 0f
            drawRect(fill, size = Size(size.width * fraction, size.height))
            val x = (size.width * (db - AudioThreshold.MIN_DB) / span)
                .coerceIn(1.5.dp.toPx(), maxOf(1.5.dp.toPx(), size.width - 1.5.dp.toPx()))
            drawLine(marker, Offset(x, 0f), Offset(x, size.height), strokeWidth = 3.dp.toPx())
        }
        Slider(value = db, onValueChange = onChange, onValueChangeFinished = onFinished,
            valueRange = AudioThreshold.MIN_DB..AudioThreshold.MAX_DB,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "音量門檻，左側較靈敏，右側較不靈敏" })
        Text("左：較靈敏，容易收到小聲與背景聲音；右：較不靈敏。收音中可即時調整，放開後保存。",
            style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onReset) { Text("恢復預設") }
        Text("只影響語音觸發與切段，無法區分本人與旁人，也不會改變麥克風的收音範圍。",
            style = MaterialTheme.typography.bodySmall)
    }
}
