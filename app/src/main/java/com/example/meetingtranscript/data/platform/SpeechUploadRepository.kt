package com.example.meetingtranscript.data.platform

import com.example.meetingtranscript.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.channels.Channel

/** One ordered uploader for the active identity. Interrupted requests keep the same ID. */
class SpeechUploadRepository(
    private val store: SpeechAudioStore,
    private val upload: suspend (SpeechAudioRecord) -> SpeechSubmitResult,
    private val verifyTarget: suspend (TranscriptDestination) -> Unit,
    private val onBlocked: (TranscriptDestination, String) -> Unit = { _, _ -> },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val retryBaseMs: Long = 1_000,
    private val diagnostic: (String) -> Unit = {},
) {
    private class StorageFailure(cause: Exception) : IllegalStateException("錄音佇列讀取或保存失敗，請確認儲存空間。", cause)
    private val mutable = MutableStateFlow(SpeechUploadState())
    val state = mutable.asStateFlow()
    private var worker: Job? = null
    @Volatile private var target: TranscriptDestination? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)

    @Synchronized fun open(destination: TranscriptDestination) {
        if (target == destination && worker?.isActive == true) return
        worker?.cancel()
        target = destination
        try { refresh(destination) }
        catch (_: StorageFailure) { onBlocked(destination, "AUDIO_STORAGE_FAILED"); return }
        worker = scope.launch { run(destination) }
    }

    fun enqueue(record: SpeechAudioRecord, pcm: ByteArray) {
        check(target == record.target) { "錄音目的地已改變，請停止收音。" }
        store.create(record, pcm)
        refresh(record.target)
        wake.trySend(Unit)
    }

    suspend fun pause(): Int {
        worker?.cancelAndJoin()
        worker = null
        val destination = target ?: return 0
        refresh(destination)
        return mutable.value.pendingCount
    }

    @Synchronized fun clearView() { target = null; worker?.cancel(); worker = null; mutable.value = SpeechUploadState() }
    fun pending(destination: TranscriptDestination): Int = records().count { it.target == destination && it.status != SpeechUploadStatus.COMPLETED }

    fun retry(destination: TranscriptDestination) {
        if (target != destination) return
        // Manual retry may be useful after the server/application has been corrected.
        // Terminal errors are never automatically requeued.
        try {
            records().filter { it.target == destination && it.status == SpeechUploadStatus.FAILED }
                .forEach { save(it.copy(status = SpeechUploadStatus.PENDING, errorCode = null)) }
        } catch (_: StorageFailure) { onBlocked(destination, "AUDIO_STORAGE_FAILED"); return }
        open(destination)
        wake.trySend(Unit)
    }

    private fun records(): List<SpeechAudioRecord> = try { store.all() }
    catch (error: CancellationException) { throw error }
    catch (error: Exception) { throw StorageFailure(error) }

    private fun save(record: SpeechAudioRecord) {
        try { store.write(record) }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) { throw StorageFailure(error) }
    }

    @Synchronized private fun refresh(destination: TranscriptDestination) {
        val records = records().filter { it.target == destination }
        if (target == destination) mutable.value = SpeechUploadState(destination, records)
    }

    private suspend fun run(destination: TranscriptDestination) {
        var attempt = 0
        var cleanReceipts = true
        while (currentCoroutineContext().isActive && target == destination) {
            try {
                // A crash between receipt persistence and deletion must not retain audio forever.
                if (cleanReceipts) {
                    records().filter { it.status == SpeechUploadStatus.COMPLETED && it.target == destination }
                        .forEach { runCatching { store.deleteAudio(it.id) }.onFailure { diagnostic("AUDIO_CLEANUP_FAILED") } }
                    cleanReceipts = false
                }
                val record = records().firstOrNull { it.target == destination &&
                    it.status != SpeechUploadStatus.COMPLETED && it.status != SpeechUploadStatus.FAILED }
                if (record == null) { withTimeoutOrNull(10_000) { wake.receive() }; continue }
                verifyTarget(destination)
                currentCoroutineContext().ensureActive()
                if (target != destination) return
                save(record.copy(status = SpeechUploadStatus.UPLOADING, errorCode = null))
                refresh(destination)
                try {
                    val result = upload(record)
                    currentCoroutineContext().ensureActive()
                    save(record.copy(status = SpeechUploadStatus.COMPLETED, result = result, errorCode = null))
                    // Receipt must survive a process exit before audio is removed.
                    runCatching { store.deleteAudio(record.id) }.onFailure { diagnostic("AUDIO_CLEANUP_FAILED") }
                    attempt = 0
                } catch (error: CancellationException) { throw error }
                catch (error: StorageFailure) { throw error }
                catch (error: Exception) {
                    val code = (error as? AuthApiException)?.code ?: if (error is IllegalArgumentException)
                        "INVALID_AUDIO" else if (error.message == "AUDIO_FILE_MISSING") "AUDIO_FILE_MISSING" else "NETWORK_OR_RESPONSE_ERROR"
                    val terminal = code in setOf("VALIDATION_FAILED", "PAYLOAD_TOO_LARGE", "INVALID_AUDIO", "AUDIO_FILE_MISSING", "NOT_FOUND", "HTTP_400", "HTTP_404", "HTTP_413", "HTTP_415")
                    diagnostic(code)
                    save(record.copy(status = if (terminal) SpeechUploadStatus.FAILED else SpeechUploadStatus.PENDING, errorCode = code))
                    refresh(destination)
                    if (!terminal) throw error
                }
                refresh(destination)
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (error is StorageFailure) {
                    diagnostic("AUDIO_STORAGE_FAILED")
                    if (target == destination) onBlocked(destination, "AUDIO_STORAGE_FAILED")
                    return
                }
                val code = (error as? AuthApiException)?.code
                if (code in setOf("SESSION_REVOKED", "TOKEN_INVALID", "UNAUTHORIZED", "ACCOUNT_DISABLED", "USER_DISABLED",
                        "ACCOUNT_CHANGED", "SERVER_CHANGED", "ROOM_CLOSED", "ROOM_NOT_FOUND", "NOT_ROOM_MEMBER")) {
                    diagnostic(code ?: "UNAUTHORIZED")
                    if (target == destination) onBlocked(destination, code ?: "UNAUTHORIZED")
                    return
                }
                // Keep all bytes and identity. No automatic join or cross-server fallback.
                delay((retryBaseMs * when (attempt++) { 0 -> 1; 1 -> 3; else -> 10 }).coerceAtMost(30_000))
            }
        }
    }
}
