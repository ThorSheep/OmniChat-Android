package com.example.meetingtranscript.domain

import java.time.Instant
import java.util.UUID

enum class CaptureMode { SYSTEM, SPEECH_UPLOAD }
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
