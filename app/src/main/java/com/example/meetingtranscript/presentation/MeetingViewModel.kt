package com.example.meetingtranscript.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.meetingtranscript.data.platform.AuthApiException
import com.example.meetingtranscript.data.platform.normalizeRoomCode
import com.example.meetingtranscript.domain.MeetingRepository
import com.example.meetingtranscript.domain.RemoteMeetingRoom
import com.example.meetingtranscript.domain.SavedDiscussionRoom
import com.example.meetingtranscript.domain.SavedDiscussionRooms
import com.example.meetingtranscript.domain.SavedDiscussionRoomRepository
import com.example.meetingtranscript.domain.TranscriptDestination
import com.example.meetingtranscript.data.platform.RemoteTranscriptSubmissionRepository
import com.example.meetingtranscript.domain.RemoteDiscussionState
import com.example.meetingtranscript.domain.RemoteRoomPreview
import com.example.meetingtranscript.domain.RemoteRoomStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.Locale

/** Events for the existing add-entry callback, including its read-only preview step. */
sealed interface RoomEntryAction {
    data class EditCode(val code: String) : RoomEntryAction
    data object Lookup : RoomEntryAction
    data object Save : RoomEntryAction
    data object Reset : RoomEntryAction
}

sealed interface RoomEntryStatus {
    data object Idle : RoomEntryStatus
    data object Checking : RoomEntryStatus
    data class Ready(val room: RemoteRoomPreview) : RoomEntryStatus
    data class Failed(val message: String) : RoomEntryStatus
    data class Saved(val entryId: String) : RoomEntryStatus
}

data class RoomEntryUiState(val code: String = "", val status: RoomEntryStatus = RoomEntryStatus.Idle)

sealed interface MeetingStatus {
    data object Idle : MeetingStatus
    data object Loading : MeetingStatus
    data object Joining : MeetingStatus
    data object Leaving : MeetingStatus
    data object Saving : MeetingStatus
}

data class MeetingUiState(
    val serverId: String? = null,
    val userId: String? = null,
    val room: RemoteMeetingRoom? = null,
    val status: MeetingStatus = MeetingStatus.Idle,
    val message: String? = null,
    val requiresLogin: Boolean = false,
    val saved: SavedDiscussionRooms = SavedDiscussionRooms(),
    val pendingChangeCount: Int? = null,
    val joinedNavigationId: String? = null,
    val entry: RoomEntryUiState = RoomEntryUiState(),
) {
    val busy: Boolean get() = status != MeetingStatus.Idle
}

/** Results are fenced by identity and revision, including requests that ignore cancellation. */
class MeetingViewModel(
    private val repository: MeetingRepository,
    private val savedRooms: SavedDiscussionRoomRepository,
    private val actionScope: CoroutineScope? = null,
    private val discussion: RemoteTranscriptSubmissionRepository? = null,
) : ViewModel() {
    private val mutableState = MutableStateFlow(MeetingUiState())
    val state = mutableState.asStateFlow()
    private var revision = 0L
    private var request: Job? = null
    private var pendingChange: (() -> Unit)? = null
    private var baseUrl: String? = null
    private var lookupRevision = 0L
    private var lookupRequest: Job? = null
    val discussionState = discussion?.state ?: MutableStateFlow(RemoteDiscussionState()).asStateFlow()

    fun bind(serverId: String?, userId: String?, serverUrl: String? = null) {
        if (mutableState.value.serverId == serverId && mutableState.value.userId == userId && baseUrl == serverUrl) return
        revision++
        request?.cancel()
        resetEntry()
        baseUrl = serverUrl
        pendingChange = null
        if (serverId == null || userId == null) discussion?.clearView()
        mutableState.value = MeetingUiState(serverId = serverId, userId = userId)
        if (serverId != null && userId != null) reload()
    }

    fun reload() = runRequest(MeetingStatus.Loading) { server -> repository.current(server) }

    fun roomUpdated(room: RemoteMeetingRoom) {
        if (mutableState.value.room?.id != room.id || mutableState.value.busy) return
        mutableState.value = mutableState.value.copy(room = room)
        updateSaved { saved -> saved.copy(entries = saved.entries.map {
            if (it.roomId == room.id) it.copy(name = room.name, code = room.code) else it
        }) }
    }

    fun add(action: RoomEntryAction) {
        if (mutableState.value.busy) return
        when (action) {
            RoomEntryAction.Reset -> resetEntry()
            is RoomEntryAction.EditCode -> {
                val code = action.code.trim().uppercase(Locale.ROOT)
                if (code != mutableState.value.entry.code) {
                    resetEntry()
                    mutableState.value = mutableState.value.copy(entry = RoomEntryUiState(code))
                }
            }
            RoomEntryAction.Lookup -> lookupEntry()
            RoomEntryAction.Save -> saveEntry()
        }
    }

    private fun resetEntry() {
        lookupRevision++
        lookupRequest?.cancel()
        lookupRequest = null
        mutableState.value = mutableState.value.copy(entry = RoomEntryUiState())
    }

    /** This path never pauses the sender, microphone or current room subscription. */
    private fun lookupEntry() {
        val previous = mutableState.value
        val server = previous.serverId ?: return
        val user = previous.userId ?: return
        if (previous.requiresLogin) return
        lookupRevision++
        lookupRequest?.cancel()
        val normalized = try { normalizeRoomCode(previous.entry.code) }
        catch (error: IllegalArgumentException) {
            mutableState.value = previous.copy(entry = previous.entry.copy(
                status = RoomEntryStatus.Failed(error.message ?: "代碼格式不正確。")))
            return
        }
        val ticket = lookupRevision
        val url = baseUrl
        mutableState.value = previous.copy(entry = RoomEntryUiState(normalized, RoomEntryStatus.Checking))
        lookupRequest = (actionScope ?: viewModelScope).launch {
            fun isCurrent(): Boolean = ticket == lookupRevision && baseUrl == url &&
                mutableState.value.serverId == server && mutableState.value.userId == user &&
                mutableState.value.entry.code == normalized && !mutableState.value.requiresLogin
            try {
                val room = repository.lookup(server, normalized)
                if (!isCurrent()) return@launch
                if (room.status != RemoteRoomStatus.OPEN) throw AuthApiException("ROOM_CLOSED")
                check(room.code == normalized && room.id.isNotBlank() && room.name.isNotBlank())
                mutableState.value = mutableState.value.copy(entry = RoomEntryUiState(normalized, RoomEntryStatus.Ready(room)))
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (!isCurrent()) return@launch
                val code = (error as? AuthApiException)?.code
                val needsLogin = code in setOf("SESSION_REVOKED", "TOKEN_INVALID", "UNAUTHORIZED", "ACCOUNT_DISABLED", "USER_DISABLED")
                val message = when (code) {
                    "ROOM_NOT_FOUND" -> "找不到此代碼的討論室，請確認目前伺服器與代碼。"
                    "ROOM_CLOSED" -> "討論室已關閉或封存，請向老師取得新的代碼。"
                    "VALIDATION_FAILED" -> "代碼格式不正確，請確認後重試。"
                    "RATE_LIMITED" -> "查詢太頻繁，請稍後重試。"
                    else -> when {
                        needsLogin -> "登入已失效，請重新登入後查詢。"
                        error is java.io.IOException -> "查詢連線失敗，請確認網路與伺服器後重試。"
                        else -> "無法取得討論室資料，請稍後重試。"
                    }
                }
                if (needsLogin) {
                    revision++
                    request?.cancel()
                }
                mutableState.value = mutableState.value.copy(
                    entry = RoomEntryUiState(normalized, RoomEntryStatus.Failed(message)),
                    requiresLogin = needsLogin,
                    room = if (needsLogin) null else mutableState.value.room,
                    message = if (needsLogin) message else mutableState.value.message,
                    status = if (needsLogin) MeetingStatus.Idle else mutableState.value.status,
                )
                if (needsLogin) {
                    discussion?.pause()
                    discussion?.clearView()
                }
            }
        }
    }

    private fun saveEntry() {
        val previous = mutableState.value
        if (previous.requiresLogin) return
        val preview = (previous.entry.status as? RoomEntryStatus.Ready)?.room
        if (preview == null || preview.code != previous.entry.code) {
            mutableState.value = previous.copy(entry = previous.entry.copy(
                status = RoomEntryStatus.Failed("請先查詢並確認討論室名稱，再儲存。")))
            return
        }
        val entry = SavedDiscussionRoom(code = preview.code, roomId = preview.id, name = preview.name)
        updateSaved(savedEntryId = entry.id) { rooms ->
            require(rooms.entries.none { it.code == entry.code || it.roomId == entry.roomId }) {
                "此討論室已在列表中；若代碼已變更，請先移除舊入口再儲存。"
            }
            rooms.copy(entries = rooms.entries + entry)
        }
    }

    fun remove(id: String) {
        val entry = mutableState.value.saved.entries.firstOrNull { it.id == id } ?: return
        val active = mutableState.value.room
        if (active != null && (entry.roomId == active.id || entry.code == active.code)) {
            mutableState.value = mutableState.value.copy(message = "請先退出此討論室，再移除本機入口。")
            return
        }
        updateSaved { rooms -> rooms.copy(entries = rooms.entries.filterNot { it.id == id },
            recentId = rooms.recentId?.takeUnless { it == id }) }
    }

    private fun validatedCode(code: String): String? = try { normalizeRoomCode(code) }
    catch (error: IllegalArgumentException) {
        mutableState.value = mutableState.value.copy(message = error.message)
        null
    }

    private fun updateSaved(savedEntryId: String? = null, transform: (SavedDiscussionRooms) -> SavedDiscussionRooms) {
        val previous = mutableState.value
        val server = previous.serverId ?: return
        val user = previous.userId ?: return
        if (previous.busy || previous.requiresLogin) return
        val ticket = ++revision
        mutableState.value = previous.copy(status = MeetingStatus.Saving, message = null)
        request = (actionScope ?: viewModelScope).launch {
            try {
                val loaded = savedRooms.load(server, user)
                if (ticket != revision) return@launch
                val updated = transform(loaded)
                savedRooms.save(server, user, updated)
                if (ticket == revision) mutableState.value = mutableState.value.copy(saved = updated, status = MeetingStatus.Idle,
                    entry = if (savedEntryId == null) mutableState.value.entry
                        else mutableState.value.entry.copy(status = RoomEntryStatus.Saved(savedEntryId)))
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (ticket == revision) {
                    val message = if (error is IllegalArgumentException) error.message ?: "無法保存討論室列表。"
                        else "無法保存討論室列表，請重試。"
                    mutableState.value = mutableState.value.copy(status = MeetingStatus.Idle, message = message,
                        entry = if (savedEntryId == null) mutableState.value.entry
                            else mutableState.value.entry.copy(status = RoomEntryStatus.Failed(message)))
                }
            }
        }
    }

    fun join(code: String) {
        if (mutableState.value.busy) return
        val normalized = validatedCode(code) ?: return
        runRequest(MeetingStatus.Joining) { server -> repository.join(server, normalized) }
    }

    fun leave() {
        val room = mutableState.value.room ?: return
        runRequest(MeetingStatus.Leaving) { server -> repository.leave(server, room.id); null }
    }

    fun openDiscussion() {
        val state = mutableState.value
        val server = state.serverId ?: return
        val user = state.userId ?: return
        val room = state.room ?: return
        val url = baseUrl ?: return
        discussion?.open(TranscriptDestination(server, user, room.id, url))
    }
    fun retrySubmissions() { discussion?.retryCurrent() }
    fun confirmChange() {
        val action = pendingChange ?: return
        pendingChange = null
        mutableState.value = mutableState.value.copy(pendingChangeCount = null)
        action()
    }
    fun cancelChange() {
        pendingChange = null
        mutableState.value = mutableState.value.copy(pendingChangeCount = null)
        openDiscussion()
    }

    private fun runRequest(status: MeetingStatus, approved: Boolean = false, action: suspend (String) -> RemoteMeetingRoom?) {
        val previous = mutableState.value
        val serverId = previous.serverId ?: return
        if (previous.userId == null || previous.busy || previous.requiresLogin) return
        val ticket = ++revision
        mutableState.value = previous.copy(status = status, message = null)
        request = (actionScope ?: viewModelScope).launch {
            try {
                if (status != MeetingStatus.Loading && !approved) {
                    val count = discussion?.pause() ?: 0
                    if (ticket != revision) return@launch
                    if (count > 0) {
                        pendingChange = { runRequest(status, true, action) }
                        mutableState.value = mutableState.value.copy(status = MeetingStatus.Idle, pendingChangeCount = count)
                        return@launch
                    }
                }
                val userId = requireNotNull(previous.userId)
                val saved = savedRooms.load(serverId, userId)
                if (ticket != revision) return@launch
                mutableState.value = mutableState.value.copy(saved = saved)
                val room = action(serverId)
                if (ticket != revision) return@launch
                // Remote membership is authoritative even if saving the local bookmark fails.
                mutableState.value = mutableState.value.copy(room = room)
                if (room == null) discussion?.clearView()
                if (room != null) {
                    val updated = saved.remember(room)
                    try {
                        savedRooms.save(serverId, userId, updated)
                        if (ticket == revision) mutableState.value = mutableState.value.copy(saved = updated)
                    } catch (error: CancellationException) { throw error }
                    catch (_: Exception) {
                        if (ticket == revision) mutableState.value = mutableState.value.copy(saved = updated,
                            message = "已加入討論室，但本機入口保存失敗，請按更新狀態重試。")
                    }
                }
                if (ticket == revision) {
                    if (room != null) openDiscussion()
                    mutableState.value = mutableState.value.copy(status = MeetingStatus.Idle,
                        joinedNavigationId = if (status == MeetingStatus.Joining && room != null) UUID.randomUUID().toString()
                            else mutableState.value.joinedNavigationId)
                }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (ticket != revision) return@launch
                val code = (error as? AuthApiException)?.code
                val needsLogin = code in setOf("SESSION_REVOKED", "TOKEN_INVALID", "UNAUTHORIZED", "ACCOUNT_DISABLED", "USER_DISABLED")
                val message = when (code) {
                    "ROOM_NOT_FOUND" -> "找不到討論室，代碼可能已失效。請確認伺服器與代碼；可移除失效的本機入口，再新增老師提供的代碼。"
                    "ROOM_CLOSED" -> "討論室已關閉或封存。可移除本機入口，並向老師取得新的代碼。"
                    "VALIDATION_FAILED" -> "代碼格式不正確，請確認後重試。"
                    "RATE_LIMITED" -> "操作太頻繁，請稍後重試。"
                    else -> when {
                        needsLogin -> "登入已失效，請前往使用者設定重新登入。"
                        error is java.io.IOException -> "連線失敗。若剛才已送出加入或退出，請按「更新狀態」確認伺服器結果。"
                        else -> "無法更新討論室，請稍後重試。"
                    }
                }
                mutableState.value = mutableState.value.copy(
                    room = if (needsLogin) null else previous.room,
                    status = MeetingStatus.Idle, message = message, requiresLogin = needsLogin,
                )
                if (needsLogin) {
                    discussion?.pause()
                    discussion?.clearView()
                } else openDiscussion()
            }
        }
    }
}

class MeetingViewModelFactory(private val repository: MeetingRepository, private val savedRooms: SavedDiscussionRoomRepository,
    private val discussion: RemoteTranscriptSubmissionRepository? = null) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = MeetingViewModel(repository, savedRooms, discussion = discussion) as T
}
