package com.example.meetingtranscript.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.meetingtranscript.domain.AppUpdate
import com.example.meetingtranscript.domain.AppUpdateRepository
import com.example.meetingtranscript.domain.UpdateInstallLaunch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class UpdatePhase {
    IDLE, CHECKING, AVAILABLE, DOWNLOADING, DOWNLOADED, PREPARING_INSTALL,
    CONFIRM_PENDING, WAITING_FOREGROUND, WAITING_PERMISSION, INSTALLER_OPEN,
}
data class AppUpdateState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val update: AppUpdate? = null,
    val progress: Int = -1,
    val apkPath: String? = null,
    val message: String? = null,
    val prompt: Boolean = false,
    val pending: Int = 0,
    val foreground: Boolean = false,
)

class AppUpdateViewModel(
    private val repository: AppUpdateRepository,
    private val prepareInstallation: suspend () -> Int,
    private val launchInstaller: (String) -> UpdateInstallLaunch,
    private val actionScope: CoroutineScope? = null,
    private val canInstall: () -> Boolean = { true },
) : ViewModel() {
    private val mutable = MutableStateFlow(AppUpdateState())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var checkOnNextForeground = true
    private var pendingApproved = false

    /** Called when the Activity resumes, never by navigation or recomposition. */
    fun onForeground() {
        if (mutable.value.foreground) return
        val shouldCheck = checkOnNextForeground
        checkOnNextForeground = false
        mutable.update { it.copy(foreground = true) }
        when (mutable.value.phase) {
            UpdatePhase.WAITING_FOREGROUND -> resumeInstallationAfterJob()
            UpdatePhase.WAITING_PERMISSION -> {
                val permitted = runCatching(canInstall).getOrDefault(false)
                if (permitted) {
                    mutable.update { it.copy(phase = UpdatePhase.WAITING_FOREGROUND) }
                    resumeInstallationAfterJob()
                } else {
                    pendingApproved = false
                    mutable.update { it.copy(phase = UpdatePhase.DOWNLOADED, prompt = true,
                        message = "尚未允許此來源安裝更新；可稍後重新嘗試，或繼續使用目前版本。") }
                }
            }
            UpdatePhase.INSTALLER_OPEN -> {
                pendingApproved = false
                mutable.update { it.copy(phase = UpdatePhase.DOWNLOADED, prompt = false,
                    message = "已返回 App；若未完成安裝，可在此重新嘗試。") }
            }
            UpdatePhase.CHECKING, UpdatePhase.DOWNLOADING, UpdatePhase.PREPARING_INSTALL,
            UpdatePhase.CONFIRM_PENDING -> Unit
            else -> if (shouldCheck) check(automatic = true)
        }
    }

    fun onBackground(changingConfigurations: Boolean = false) {
        mutable.update { it.copy(foreground = false) }
        if (!changingConfigurations) checkOnNextForeground = true
    }

    /** Pause blocks installer launches, but transient dialogs do not schedule another check. */
    fun onPause() { mutable.update { it.copy(foreground = false) } }

    private fun resumeInstallationAfterJob() {
        val active = job
        if (active?.isActive == true) active.invokeOnCompletion {
            (actionScope ?: viewModelScope).launch {
                if (mutable.value.foreground && mutable.value.phase == UpdatePhase.WAITING_FOREGROUND)
                    install(allowPending = pendingApproved)
            }
        } else install(allowPending = pendingApproved)
    }

    fun check(automatic: Boolean = false) {
        if (job?.isActive == true || mutable.value.apkPath != null) return
        mutable.update { it.copy(phase = UpdatePhase.CHECKING, message = null, prompt = false) }
        job = (actionScope ?: viewModelScope).launch {
            try {
                val update = repository.check(automatic)
                mutable.update { it.copy(phase = if (update == null) UpdatePhase.IDLE else UpdatePhase.AVAILABLE,
                    update = update, prompt = automatic && update != null,
                    message = if (update == null && !automatic) "目前沒有可用的新版本。" else null) }
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) {
                mutable.update { it.copy(phase = if (it.update == null) UpdatePhase.IDLE else UpdatePhase.AVAILABLE,
                    message = "無法檢查更新，請確認網路或稍後重試。") }
            }
        }
    }

    fun dismissPrompt() { mutable.update { it.copy(prompt = false) } }

    fun download() {
        if (job?.isActive == true) return
        if (mutable.value.phase != UpdatePhase.AVAILABLE) return
        val update = mutable.value.update ?: return
        pendingApproved = false
        mutable.update { it.copy(phase = UpdatePhase.DOWNLOADING, message = null, prompt = true, progress = -1, apkPath = null) }
        job = (actionScope ?: viewModelScope).launch {
            try {
                val path = repository.download(update) { progress -> mutable.update { it.copy(progress = progress) } }
                mutable.update { it.copy(phase = UpdatePhase.DOWNLOADED, apkPath = path, progress = 100,
                    prompt = false, message = "下載及驗證完成，正在準備安裝。") }
                // Continue inside this job; calling install() here would be blocked by its own job guard.
                prepareAndInstall()
            } catch (error: CancellationException) {
                mutable.update { it.copy(phase = UpdatePhase.AVAILABLE, prompt = false, message = "已取消下載。") }
                throw error
            } catch (error: Exception) {
                mutable.update { it.copy(phase = UpdatePhase.AVAILABLE, prompt = true, message = error.message?.takeIf { text ->
                    text.startsWith("更新") || text.startsWith("此 APK")
                } ?: "下載或驗證失敗，請確認網路、儲存空間與安裝版本後重試。") }
            }
        }
    }

    fun cancelDownload() { if (mutable.value.phase == UpdatePhase.DOWNLOADING) job?.cancel() }

    fun install(allowPending: Boolean = false) {
        if (job?.isActive == true) return
        if (mutable.value.phase !in setOf(UpdatePhase.DOWNLOADED, UpdatePhase.WAITING_FOREGROUND, UpdatePhase.CONFIRM_PENDING)) return
        if (mutable.value.apkPath == null) return
        pendingApproved = allowPending
        job = (actionScope ?: viewModelScope).launch { prepareAndInstall() }
    }

    private suspend fun prepareAndInstall() {
        val path = mutable.value.apkPath ?: return
        if (!mutable.value.foreground) {
            mutable.update { it.copy(phase = UpdatePhase.WAITING_FOREGROUND, prompt = false,
                message = "更新已下載，返回 App 後會繼續安裝。") }
            return
        }
        mutable.update { it.copy(phase = UpdatePhase.PREPARING_INSTALL, prompt = false, message = null) }
        try {
            val count = prepareInstallation()
            if (!mutable.value.foreground) {
                mutable.update { it.copy(phase = UpdatePhase.WAITING_FOREGROUND,
                    message = "已停止收音並保存資料，返回 App 後會繼續確認安裝。") }
            } else if (count > 0 && !pendingApproved) {
                mutable.update { it.copy(phase = UpdatePhase.CONFIRM_PENDING, pending = count) }
            } else when (launchInstaller(path)) {
                UpdateInstallLaunch.PERMISSION_REQUESTED -> mutable.update { it.copy(phase = UpdatePhase.WAITING_PERMISSION,
                    message = "請允許此來源安裝更新，返回 App 後會自動繼續。") }
                UpdateInstallLaunch.INSTALLER_OPENED -> {
                    pendingApproved = false
                    mutable.update { it.copy(phase = UpdatePhase.INSTALLER_OPEN, pending = 0,
                        message = "已開啟 Android 安裝確認；若取消，可稍後重試。") }
                }
            }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) {
            pendingApproved = false
            mutable.update { it.copy(phase = UpdatePhase.DOWNLOADED, prompt = true,
                message = "未能安全啟動安裝，請確認收音已停止、更新檔案及安裝權限後重試。") }
        }
    }

    fun cancelInstall() {
        if (mutable.value.phase != UpdatePhase.CONFIRM_PENDING) return
        pendingApproved = false
        mutable.update { it.copy(phase = UpdatePhase.DOWNLOADED, prompt = false, pending = 0,
            message = "已取消安裝，更新檔案仍保留，可稍後重試。") }
    }
}

class AppUpdateViewModelFactory(
    private val repository: AppUpdateRepository,
    private val prepareInstallation: suspend () -> Int,
    private val launchInstaller: (String) -> UpdateInstallLaunch,
    private val canInstall: () -> Boolean = { true },
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(AppUpdateViewModel::class.java))
        return AppUpdateViewModel(repository, prepareInstallation, launchInstaller, canInstall = canInstall) as T
    }
}
