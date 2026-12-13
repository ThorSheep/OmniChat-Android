package com.example.meetingtranscript.data.platform

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import com.example.meetingtranscript.domain.PcmUtterance
import com.example.meetingtranscript.domain.UtteranceSegmenter
import com.example.meetingtranscript.domain.AudioThreshold
import java.time.Instant

/** Continuous capture; cutting files never closes/reopens the microphone. */
class PcmUtteranceRecorder(
    context: Context,
    private val onUtterance: (Instant, Long, Int, ByteArray) -> Unit,
    private val onMeter: (String, Float) -> Unit,
    private val onFailure: (String) -> Unit,
    private val thresholdDb: () -> Float = { AudioThreshold.defaultDb },
) {
    private val manager = context.applicationContext.getSystemService(AudioManager::class.java)
    private var audio: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    private var originalMode = AudioManager.MODE_NORMAL
    private var previousCommunication: AudioDeviceInfo? = null
    private var selectedCommunicationId: Int? = null
    private var startedSco = false
    private val rate = 16_000

    @Suppress("MissingPermission", "DEPRECATION")
    fun start() {
        check(!running)
        originalMode = manager.mode
        try {
            // Routing is a preference; the actual AudioRecord route is reported below.
            if (Build.VERSION.SDK_INT >= 31) {
                previousCommunication = manager.communicationDevice
                val headset = runCatching { manager.availableCommunicationDevices.firstOrNull { it.isBluetooth() } }.getOrNull()
                if (headset != null) {
                    manager.mode = AudioManager.MODE_IN_COMMUNICATION
                    if (manager.setCommunicationDevice(headset)) selectedCommunicationId = headset.id
                }
            } else if (runCatching { manager.getDevices(AudioManager.GET_DEVICES_INPUTS).any { it.isBluetooth() } }.getOrDefault(false)) {
                manager.mode = AudioManager.MODE_IN_COMMUNICATION
                manager.startBluetoothSco()
                manager.isBluetoothScoOn = true
                startedSco = true
            }
            val format = AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            val minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(minimum > 0) { "裝置不支援 16 kHz 單聲道錄音。" }
            val recorder = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(format).setBufferSizeInBytes(maxOf(minimum * 2, 6400)).build()
            audio = recorder
            check(recorder.state == AudioRecord.STATE_INITIALIZED) { "無法初始化錄音器。" }
            val preferred = runCatching { manager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.isBluetooth() } }.getOrNull()
            if (preferred != null) recorder.setPreferredDevice(preferred)
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "無法啟動麥克風。" }
            running = true
            val startedAt = Instant.now()
            thread = Thread({ capture(recorder, startedAt) }, "OmniChat-PCM").also { it.start() }
        } catch (error: Exception) {
            running = false
            audio?.release(); audio = null
            restoreRoute()
            throw error
        }
    }

    fun stop() {
        running = false
        runCatching { audio?.stop() }
        val active = thread
        if (active != null && active !== Thread.currentThread()) {
            active.join(3_000)
            check(!active.isAlive) { "錄音仍在保存，請稍後再停止或切換。" }
        }
        thread = null
    }

    private fun capture(recorder: AudioRecord, startedAt: Instant) {
        val segmenter = UtteranceSegmenter(rate)
        val samples = ShortArray(rate / 50)
        var processed = 0L
        var lastMeter = 0L
        var stableRoute: Int? = null
        fun deliver(utterance: PcmUtterance?) {
            if (utterance == null) return
            val pcm = ByteArray(utterance.samples.size * 2)
            utterance.samples.forEachIndexed { i, value ->
                pcm[i * 2] = (value.toInt() and 255).toByte()
                pcm[i * 2 + 1] = (value.toInt() shr 8).toByte()
            }
            onUtterance(startedAt.plusNanos(utterance.startSample * 1_000_000_000L / rate),
                utterance.samples.size * 1000L / rate, rate, pcm)
        }
        try {
            while (running) {
                val count = recorder.read(samples, 0, samples.size, AudioRecord.READ_BLOCKING)
                if (!running) break
                if (count <= 0) android.util.Log.w("OmniChatPCM", "read_error=$count")
                check(count > 0) { "麥克風讀取失敗。" }
                segmenter.updateThreshold(AudioThreshold.amplitude(thresholdDb()))
                deliver(segmenter.accept(samples.copyOf(count)))
                processed += count
                if (processed - lastMeter >= rate / 10) {
                    val route = recorder.routedDevice
                    if (processed >= rate && route != null) {
                        check(stableRoute == null || stableRoute == route.id) { "收音裝置已變更，請確認耳機後重新開始。" }
                        stableRoute = route.id
                    }
                    onMeter(route?.productName?.toString() ?: "系統路由尚未確認", segmenter.level.coerceIn(0f, 1f))
                    lastMeter = processed
                }
            }
        } catch (error: Exception) {
            onFailure(if (error is SecurityException) "麥克風或藍牙權限已失效，請檢查權限後重試。"
                else error.message?.takeIf { it in setOf("麥克風讀取失敗。", "收音裝置已變更，請確認耳機後重新開始。", "待送錄音空間已滿，請先恢復連線完成上傳。") }
                    ?: "錄音或待送資料保存失敗，請停止後檢查裝置與儲存空間。")
        } finally {
            try { deliver(segmenter.finish()) }
            catch (_: Exception) { onFailure("最後一段錄音保存失敗，請確認儲存空間。") }
            running = false
            runCatching { recorder.stop() }; recorder.release(); audio = null
            restoreRoute()
        }
    }

    @Suppress("DEPRECATION")
    private fun restoreRoute() {
        runCatching {
            if (Build.VERSION.SDK_INT >= 31 && selectedCommunicationId != null && manager.communicationDevice?.id == selectedCommunicationId) {
                val previous = previousCommunication
                if (previous == null) manager.clearCommunicationDevice() else manager.setCommunicationDevice(previous)
            }
            if (startedSco) { manager.isBluetoothScoOn = false; manager.stopBluetoothSco() }
            if (manager.mode == AudioManager.MODE_IN_COMMUNICATION) manager.mode = originalMode
        }
        selectedCommunicationId = null; previousCommunication = null; startedSco = false
    }

    private fun AudioDeviceInfo.isBluetooth() = type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || type == AudioDeviceInfo.TYPE_BLE_HEADSET
}
