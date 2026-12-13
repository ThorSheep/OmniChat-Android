package com.example.meetingtranscript.data.platform

import android.content.Context
import com.example.meetingtranscript.domain.*
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.util.UUID
import org.json.JSONObject

/** Private durable PCM files plus receipts; no audio or text is written to logs. */
class SpeechAudioOutbox(context: Context) : SpeechAudioStore {
    private val directory = File(context.applicationContext.filesDir, "speech_outbox")
    private val preferences = context.applicationContext.getSharedPreferences("speech_outbox", Context.MODE_PRIVATE)

    fun audioFile(id: String): File {
        require(UUID.fromString(id).toString() == id)
        return File(directory, "$id.pcm")
    }

    @Synchronized override fun all(): List<SpeechAudioRecord> = preferences.all.values.map { raw ->
        val j = JSONObject(raw as String)
        val result = j.optJSONObject("result")?.let {
            SpeechSubmitResult(it.optString("messageId").takeIf { value -> value.isNotEmpty() },
                it.optString("serverTs").takeIf { value -> value.isNotEmpty() }?.let(Instant::parse),
                it.getBoolean("duplicate"), it.getString("text"), it.getString("lang"), it.getBoolean("empty"),
                if (it.isNull("sttMs")) null else it.getLong("sttMs"))
        }
        SpeechAudioRecord(j.getString("id"), TranscriptDestination(j.getString("serverId"), j.getString("userId"),
            j.getString("roomId"), j.getString("baseUrl")), Instant.parse(j.getString("startedAt")),
            j.getLong("durationMs"), j.getInt("sampleRate"), SpeechUploadStatus.valueOf(j.getString("status")),
            result, j.optString("errorCode").takeIf { it.isNotEmpty() })
    }.sortedWith(compareBy<SpeechAudioRecord> { it.startedAt }.thenBy { it.id })

    @Synchronized override fun create(record: SpeechAudioRecord, pcm: ByteArray) {
        require(record.status == SpeechUploadStatus.PENDING && pcm.isNotEmpty() && pcm.size % 2 == 0)
        check(directory.mkdirs() || directory.isDirectory)
        check(directory.listFiles().orEmpty().sumOf { it.length() } + pcm.size <= 50L * 1024 * 1024) {
            "待送錄音空間已滿，請先恢復連線完成上傳。"
        }
        val file = audioFile(record.id)
        check(!file.exists() && !preferences.contains(record.id))
        val temporary = File(directory, "${record.id}.part")
        FileOutputStream(temporary).use { it.write(pcm); it.fd.sync() }
        check(temporary.renameTo(file))
        write(record)
    }

    @Synchronized override fun write(record: SpeechAudioRecord) {
        audioFile(record.id) // Validate path even when only saving a receipt.
        val target = record.target
        val j = JSONObject().put("id", record.id).put("serverId", target.serverId).put("userId", target.userId)
            .put("roomId", target.roomId).put("baseUrl", target.baseUrl).put("startedAt", record.startedAt.toString())
            .put("durationMs", record.durationMs).put("sampleRate", record.sampleRate).put("status", record.status.name)
            .put("errorCode", record.errorCode.orEmpty())
        record.result?.let {
            j.put("result", JSONObject().put("messageId", it.messageId.orEmpty()).put("serverTs", it.serverTs?.toString().orEmpty())
                .put("duplicate", it.duplicate).put("text", it.text).put("lang", it.lang).put("empty", it.empty)
                .put("sttMs", it.sttMs ?: JSONObject.NULL))
        }
        check(preferences.edit().putString(record.id, j.toString()).commit()) { "錄音佇列保存失敗，請停止後重試。" }
    }

    @Synchronized override fun deleteAudio(id: String) {
        val file = audioFile(id)
        if (!file.exists()) return
        val receipt = JSONObject(requireNotNull(preferences.getString(id, null)))
        check(receipt.getString("status") == SpeechUploadStatus.COMPLETED.name && receipt.optJSONObject("result") != null)
        check(file.delete()) { "錄音已送出，但本機音檔清理失敗。" }
    }
}
