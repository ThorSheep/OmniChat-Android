package com.example.meetingtranscript.presentation

import com.example.meetingtranscript.domain.AppUpdate
import com.example.meetingtranscript.domain.AppUpdateRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class AppUpdateViewModelTest {
    private class FakeUpdates : AppUpdateRepository {
        var failDownload = false
        override suspend fun check(automatic: Boolean) = AppUpdate("v0.1.3", "test", "apk", "sha", "app.apk")
        override suspend fun download(update: AppUpdate, progress: (Int) -> Unit): String {
            if (failDownload) error("更新校驗失敗，請重新下載。")
            progress(100)
            return "/fake/app.apk"
        }
    }

    @Test fun pendingDataRequiresExplicitApprovalAndStopsBeforeLaunching() = runBlocking {
        val events = mutableListOf<String>()
        val model = AppUpdateViewModel(FakeUpdates(), { events += "stop-and-save"; 2 },
            { events += "install"; "opened" }, this)
        model.check()
        withTimeout(3000) { model.state.first { it.phase == UpdatePhase.AVAILABLE } }; yield()
        model.download()
        withTimeout(3000) { model.state.first { it.phase == UpdatePhase.DOWNLOADED } }; yield()
        model.install()
        withTimeout(3000) { model.state.first { it.phase == UpdatePhase.CONFIRM_PENDING } }; yield()
        assertEquals(listOf("stop-and-save"), events)
        model.install(allowPending = true)
        withTimeout(3000) { model.state.first { it.phase == UpdatePhase.DOWNLOADED } }
        assertEquals(listOf("stop-and-save", "stop-and-save", "install"), events)
    }

    @Test fun failedVerificationDoesNotOfferOrLaunchInstallation() = runBlocking {
        var installed = false
        val repository = FakeUpdates().apply { failDownload = true }
        val model = AppUpdateViewModel(repository, { 0 }, { installed = true; "opened" }, this)
        model.check()
        withTimeout(3000) { model.state.first { it.phase == UpdatePhase.AVAILABLE } }; yield()
        model.download()
        withTimeout(3000) { model.state.first { it.phase == UpdatePhase.AVAILABLE } }; yield()
        model.install()
        assertNull(model.state.value.apkPath)
        assertFalse(installed)
    }

    @Test fun failingToStopCaptureNeverLaunchesInstallerAndAllowsRetry() = runBlocking {
        var installed = false
        val model = AppUpdateViewModel(FakeUpdates(), { error("stop failed") }, { installed = true; "opened" }, this)
        model.check()
        withTimeout(3000) { model.state.first { it.phase == UpdatePhase.AVAILABLE } }; yield()
        model.download()
        withTimeout(3000) { model.state.first { it.phase == UpdatePhase.DOWNLOADED } }; yield()
        model.install()
        withTimeout(3000) { model.state.first { it.phase == UpdatePhase.DOWNLOADED } }
        assertFalse(installed)
        assertNotNull(model.state.value.message)
    }
}
