package com.example.meetingtranscript.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.meetingtranscript.domain.AppUpdate
import com.example.meetingtranscript.domain.AppUpdateRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class UpdatePhase { IDLE, CHECKING, AVAILABLE, DOWNLOADING, DOWNLOADED, PREPARING_INSTALL, CONFIRM_PENDING }
data class AppUpdateState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val update: AppUpdate? = null,
    val progress: Int = -1,
    val apkPath: String? = null,
    val message: String? = null,
    val prompt: Boolean = false,
    val pending: Int = 0,
)

class AppUpdateViewModel(
    private val repository: AppUpdateRepository,
    private val prepareInstallation: suspend () -> Int,
    private val launchInstaller: (String) -> String,
    private val actionScope: CoroutineScope? = null,
) : ViewModel() {
    private val mutable = MutableStateFlow(AppUpdateState())
    val state = mutable.asStateFlow()
    private var job: Job? = null

    fun check(automatic: Boolean = false) {
        if (job?.isActive == true || mutable.value.apkPath != null) return
        if (automatic && mutable.value.update != null) return
        mutable.update { it.copy(phase = UpdatePhase.CHECKING, message = null) }
        job = (actionScope ?: viewModelScope).launch {
            try {
                val update = repository.check(automatic)
                mutable.value = AppUpdateState(phase = if (update == null) UpdatePhase.IDLE else UpdatePhase.AVAILABLE,
                    update = update, prompt = automatic && update != null,
                    message = if (update == null && !automatic) "目前沒有可用的新版本。" else null)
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
        val update = mutable.value.update ?: return
        mutable.update { it.copy(phase = UpdatePhase.DOWNLOADING, message = null, prompt = false, progress = -1, apkPath = null) }
        job = (actionScope ?: viewModelScope).launch {
            try {
                val path = repository.download(update) { progress -> mutable.update { it.copy(progress = progress) } }
                mutable.update { it.copy(phase = UpdatePhase.DOWNLOADED, apkPath = path, progress = 100,
                    message = "下載及驗證完成，可以安裝更新。") }
            } catch (error: CancellationException) {
                mutable.update { it.copy(phase = UpdatePhase.AVAILABLE, message = "已取消下載。") }
                throw error
            } catch (error: Exception) {
                mutable.update { it.copy(phase = UpdatePhase.AVAILABLE, message = error.message?.takeIf { text ->
                    text.startsWith("更新") || text.startsWith("此 APK")
                } ?: "下載或驗證失敗，請確認網路、儲存空間與安裝版本後重試。") }
            }
        }
    }

    fun cancelDownload() { if (mutable.value.phase == UpdatePhase.DOWNLOADING) job?.cancel() }

    fun install(allowPending: Boolean = false) {
        if (job?.isActive == true) return
        val path = mutable.value.apkPath ?: return
        mutable.update { it.copy(phase = UpdatePhase.PREPARING_INSTALL, prompt = false, message = null) }
        job = (actionScope ?: viewModelScope).launch {
            try {
                val count = prepareInstallation()
                if (count > 0 && !allowPending) mutable.update { it.copy(phase = UpdatePhase.CONFIRM_PENDING, pending = count) }
                else {
                    val message = launchInstaller(path)
                    mutable.update { it.copy(phase = UpdatePhase.DOWNLOADED, message = message) }
                }
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { mutable.update { it.copy(phase = UpdatePhase.DOWNLOADED,
                message = "未能安全啟動安裝，請確認收音已停止、更新檔案及安裝權限後重試。") } }
        }
    }

    fun cancelInstall() { mutable.update { it.copy(phase = UpdatePhase.DOWNLOADED) } }
}

class AppUpdateViewModelFactory(
    private val repository: AppUpdateRepository,
    private val prepareInstallation: suspend () -> Int,
    private val launchInstaller: (String) -> String,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(AppUpdateViewModel::class.java))
        return AppUpdateViewModel(repository, prepareInstallation, launchInstaller) as T
    }
}
