package com.example.meetingtranscript.data.platform

import com.example.meetingtranscript.domain.*
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

internal class MemorySpeechStore : SpeechAudioStore {
    private val rows = linkedMapOf<String, SpeechAudioRecord>()
    val deleted = mutableListOf<String>()
    @Synchronized override fun all() = rows.values.sortedWith(compareBy<SpeechAudioRecord> { it.startedAt }.thenBy { it.id })
    @Synchronized override fun create(record: SpeechAudioRecord, pcm: ByteArray) { check(!rows.containsKey(record.id)); rows[record.id] = record }
    @Synchronized override fun write(record: SpeechAudioRecord) { rows[record.id] = record }
    @Synchronized override fun deleteAudio(id: String) {
        check(rows.getValue(id).result != null && rows.getValue(id).status == SpeechUploadStatus.COMPLETED)
        if (id !in deleted) deleted += id
    }
}

class SpeechUploadRepositoryTest {
    private val target = TranscriptDestination("server", "user", "room", "https://api.invalid")
    private fun record(second: Long = 0) = SpeechAudioRecord(target = target, startedAt = Instant.EPOCH.plusSeconds(second), durationMs = 800, sampleRate = 16000)
    private fun receipt(id: String = "message", empty: Boolean = false) = SpeechSubmitResult(
        if (empty) null else id, if (empty) null else Instant.EPOCH, false, if (empty) "" else "測試", "zh-TW", empty, 123)
    private suspend fun SpeechUploadRepository.awaitState(predicate: (SpeechUploadState) -> Boolean) {
        withTimeout(3000) { state.first(predicate) }
    }

    @Test fun uploadsInRecordingOrderAndWaitsForEachResult() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = MemorySpeechStore()
        val first = record(); val second = record(1)
        store.create(first, byteArrayOf(0, 0)); store.create(second, byteArrayOf(0, 0))
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
        val repo = SpeechUploadRepository(store, { row ->
            calls += row.id
            if (row.id == first.id) { entered.complete(Unit); release.await() }
            receipt(row.id)
        }, {}, scope = scope, retryBaseMs = 1)
        try {
            repo.open(target)
            withTimeout(3000) { entered.await() }
            assertEquals(listOf(first.id), calls.toList())
            release.complete(Unit)
            repo.awaitState { it.records.size == 2 && it.pendingCount == 0 }
            assertEquals(listOf(first.id, second.id), calls.toList())
            assertEquals(2, store.deleted.size)
        } finally { repo.pause(); scope.cancel() }
    }

    @Test fun temporaryFailureRetriesTheSameIdAndKeepsRecordingIdentity() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = MemorySpeechStore(); val row = record()
        store.create(row, byteArrayOf(0, 0))
        val calls = java.util.Collections.synchronizedList(mutableListOf<SpeechAudioRecord>())
        val repo = SpeechUploadRepository(store, {
            calls += it
            if (calls.size == 1) throw IOException("offline")
            receipt()
        }, {}, scope = scope, retryBaseMs = 1)
        try {
            repo.open(target); repo.awaitState { it.records.singleOrNull()?.status == SpeechUploadStatus.COMPLETED }
            assertEquals(2, calls.size)
            assertTrue(calls.all { it.id == row.id && it.target == target && it.startedAt == row.startedAt })
            assertEquals(listOf(row.id), store.deleted)
        } finally { repo.pause(); scope.cancel() }
    }

    @Test fun emptyResponseCompletesAndDeletesAudioWithoutCreatingASecondSubmission() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = MemorySpeechStore(); val row = record(); store.create(row, byteArrayOf(0, 0))
        val repo = SpeechUploadRepository(store, { receipt(empty = true) }, {}, scope = scope)
        try {
            repo.open(target); repo.awaitState { it.records.singleOrNull()?.status == SpeechUploadStatus.COMPLETED }
            assertTrue(store.all().single().result?.empty == true)
            assertEquals(listOf(row.id), store.deleted)
        } finally { repo.pause(); scope.cancel() }
    }

    @Test fun changedAccountNeverUploadsOrDeletesTheOriginalRecording() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = MemorySpeechStore(); val row = record(); store.create(row, byteArrayOf(0, 0))
        val blocked = CompletableDeferred<String>()
        val repo = SpeechUploadRepository(store, { error("Must not upload") },
            { throw AuthApiException("ACCOUNT_CHANGED") }, { _, code -> blocked.complete(code) }, scope)
        try {
            repo.open(target)
            assertEquals("ACCOUNT_CHANGED", withTimeout(3000) { blocked.await() })
            assertEquals(SpeechUploadStatus.PENDING, store.all().single().status)
            assertTrue(store.deleted.isEmpty())
        } finally { repo.pause(); scope.cancel() }
    }

    @Test fun interruptedUploadSurvivesRepositoryRecreationAndAcceptsDuplicateReceipt() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = MemorySpeechStore(); val row = record(); store.create(row, byteArrayOf(0, 0))
        val entered = CompletableDeferred<Unit>()
        val first = SpeechUploadRepository(store, { entered.complete(Unit); awaitCancellation() }, {}, scope = scope)
        try {
            first.open(target); withTimeout(3000) { entered.await() }
            assertEquals(1, first.pause())
            assertTrue(store.deleted.isEmpty())
            val next = SpeechUploadRepository(store, { assertEquals(row.id, it.id); receipt().copy(duplicate = true) }, {}, scope = scope)
            try {
                next.open(target); next.awaitState { it.pendingCount == 0 }
                assertTrue(store.all().single().result?.duplicate == true)
            } finally { next.pause() }
        } finally { first.pause(); scope.cancel() }
    }

    @Test fun terminalErrorIsRetainedUntilExplicitRetry() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = MemorySpeechStore(); val row = record(); store.create(row, byteArrayOf(0, 0))
        var valid = false
        val repo = SpeechUploadRepository(store, { if (!valid) throw AuthApiException("VALIDATION_FAILED"); receipt() }, {}, scope = scope)
        try {
            repo.open(target); repo.awaitState { it.records.singleOrNull()?.status == SpeechUploadStatus.FAILED }
            assertEquals(1, repo.state.value.pendingCount)
            assertTrue(store.deleted.isEmpty())
            valid = true; repo.retry(target)
            repo.awaitState { it.pendingCount == 0 }
            assertEquals(row.id, store.all().single().id)
        } finally { repo.pause(); scope.cancel() }
    }
}
