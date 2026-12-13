package com.example.meetingtranscript.domain

import java.time.Instant
import java.util.UUID

enum class CaptureMode { SYSTEM, SPEECH_UPLOAD }

/** Digital RMS level, relative to full scale; this is not acoustic sound pressure. */
object AudioThreshold {
    const val MIN_DB = -60f
    const val MAX_DB = -10f
    val defaultDb: Float = (20.0 * kotlin.math.log10(0.02)).toFloat()
    fun normalized(db: Float): Float = if (db.isFinite()) db.coerceIn(MIN_DB, MAX_DB) else defaultDb
    fun amplitude(db: Float): Float = Math.pow(10.0, normalized(db) / 20.0).toFloat()
    fun levelDb(level: Float): Float = if (level.isFinite() && level > 0f)
        (20.0 * kotlin.math.log10(level.toDouble())).toFloat().coerceIn(MIN_DB, 0f) else MIN_DB
}
enum class SpeechUploadStatus { PENDING, UPLOADING, FAILED, COMPLETED }

data class SpeechSubmitResult(
    val messageId: String?, val serverTs: Instant?, val duplicate: Boolean,
    val text: String, val lang: String, val empty: Boolean, val sttMs: Long?,
)

/** Immutable identity and PCM format travel with the recording, never with the current form. */
data class SpeechAudioRecord(
    val id: String = UUID.randomUUID().toString(),
    val target: TranscriptDestination,
    val startedAt: Instant,
    val durationMs: Long,
    val sampleRate: Int,
    val status: SpeechUploadStatus = SpeechUploadStatus.PENDING,
    val result: SpeechSubmitResult? = null,
    val errorCode: String? = null,
)

data class SpeechUploadState(val target: TranscriptDestination? = null, val records: List<SpeechAudioRecord> = emptyList()) {
    val pendingCount: Int get() = records.count { it.status != SpeechUploadStatus.COMPLETED }
}

interface SpeechAudioStore {
    fun all(): List<SpeechAudioRecord>
    fun create(record: SpeechAudioRecord, pcm: ByteArray)
    fun write(record: SpeechAudioRecord)
    /** Called only after a successful/empty receipt has been durably saved. */
    fun deleteAudio(id: String)
}
