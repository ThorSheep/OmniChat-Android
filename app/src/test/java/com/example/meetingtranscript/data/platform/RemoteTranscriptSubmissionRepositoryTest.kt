package com.example.meetingtranscript.data.platform

import com.example.meetingtranscript.domain.*
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class RemoteTranscriptSubmissionRepositoryTest {
    @Test fun pauseCountsDurableAudioAndTextWithoutWaitingForTheUiCollector() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val target = TranscriptDestination("server", "user", "room", "https://api.invalid")
        val audioStore = MemorySpeechStore()
        val speech = SpeechUploadRepository(audioStore, { error("offline") }, { throw IOException("offline") }, scope = scope)
        val rows = java.util.concurrent.ConcurrentHashMap<String, RemoteDeliveryRecord>()
        val textStore = object : RemoteDeliveryStore {
            override fun all() = rows.values.toList()
            override fun write(record: RemoteDeliveryRecord) { rows[record.segment.id] = record }
        }
        val discussion = RemoteTranscriptSubmissionRepository(textStore, { error("offline") },
            { throw IOException("offline") }, {}, scope, speechUploads = speech)
        try {
            discussion.setCaptureMode(CaptureMode.SPEECH_UPLOAD)
            discussion.open(target)
            speech.enqueue(SpeechAudioRecord(target = target, startedAt = Instant.EPOCH, durationMs = 800, sampleRate = 16000), byteArrayOf(0, 0))
            discussion.capture(target, TranscriptSegment(text = "原本待送文字", startedAt = Instant.EPOCH, endedAt = Instant.EPOCH))
            assertEquals(2, discussion.pause())
            assertEquals(1, audioStore.all().size)
            assertTrue(audioStore.deleted.isEmpty())
            assertEquals(1, rows.size)
            assertEquals(CaptureMode.SPEECH_UPLOAD, discussion.state.value.captureMode)
        } finally { discussion.pause(); scope.cancel() }
    }

    @Test fun audioReceiptDoesNotCreateTextSubmissionOrDuplicateTimelineMessage() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val target = TranscriptDestination("server", "user", "room", "https://api.invalid")
        val audioStore = MemorySpeechStore()
        val speech = SpeechUploadRepository(audioStore, {
            SpeechSubmitResult("message-id", Instant.EPOCH, false, "已辨識", "zh-TW", false, 100)
        }, {}, scope = scope)
        val textStore = object : RemoteDeliveryStore {
            override fun all() = emptyList<RemoteDeliveryRecord>()
            override fun write(record: RemoteDeliveryRecord) { error("Audio must not submit text") }
        }
        val discussion = RemoteTranscriptSubmissionRepository(textStore, { error("offline") },
            { throw IOException("offline") }, {}, scope, speechUploads = speech)
        try {
            discussion.open(target)
            speech.enqueue(SpeechAudioRecord(target = target, startedAt = Instant.EPOCH, durationMs = 800, sampleRate = 16000), byteArrayOf(0, 0))
            withTimeout(3000) { discussion.state.first { it.audioRecords.singleOrNull()?.status == SpeechUploadStatus.COMPLETED } }
            assertTrue(discussion.state.value.messages.isEmpty()) // Only message:new/sync populates the timeline.
            assertTrue(discussion.state.value.records.isEmpty())
            assertEquals(0, discussion.pause())
        } finally { discussion.pause(); scope.cancel() }
    }

    @Test fun recordingModeCannotBeChangedWhileAnApplicationScopedCaptureIsActive() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val target = TranscriptDestination("server", "user", "room", "https://api.invalid")
        val store = object : RemoteDeliveryStore {
            override fun all() = emptyList<RemoteDeliveryRecord>()
            override fun write(record: RemoteDeliveryRecord) = Unit
        }
        val discussion = RemoteTranscriptSubmissionRepository(store, { error("offline") },
            { throw IOException("offline") }, {}, scope)
        try {
            discussion.setCaptureMode(CaptureMode.SPEECH_UPLOAD)
            discussion.open(target)
            discussion.recordingStarted(target, "測試輸入") {}
            discussion.setCaptureMode(CaptureMode.SYSTEM)
            assertEquals(CaptureMode.SPEECH_UPLOAD, discussion.state.value.captureMode)
            discussion.recordingStopped()
            discussion.setCaptureMode(CaptureMode.SYSTEM)
            assertEquals(CaptureMode.SYSTEM, discussion.state.value.captureMode)
        } finally { scope.cancel() }
    }
}
