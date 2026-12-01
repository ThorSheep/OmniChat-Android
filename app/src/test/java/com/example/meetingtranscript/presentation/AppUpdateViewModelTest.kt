package com.example.meetingtranscript.presentation

import com.example.meetingtranscript.domain.AppUpdate
import com.example.meetingtranscript.domain.AppUpdateRepository
import com.example.meetingtranscript.domain.UpdateInstallLaunch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class AppUpdateViewModelTest {
    private class FakeUpdates : AppUpdateRepository {
        var failDownload = false
        var checks = 0
        var downloads = 0
        var downloadGate: CompletableDeferred<Unit>? = null
        val downloadStarted = CompletableDeferred<Unit>()
        override suspend fun check(automatic: Boolean): AppUpdate {
            checks++
            return AppUpdate("v0.1.9", "test", "apk", "sha", "app.apk")
        }
        override suspend fun download(update: AppUpdate, progress: (Int) -> Unit): String {
            downloads++
            downloadStarted.complete(Unit)
            downloadGate?.await()
            if (failDownload) error("更新校驗失敗，請重新下載。")
            progress(100)
            return "/fake/app.apk"
        }
    }

    private suspend fun AppUpdateViewModel.awaitPhase(phase: UpdatePhase) {
        withTimeout(3000) { state.first { it.phase == phase } }
        yield()
    }

    @Test fun checksEveryRealForegroundButNotRotationOrRepeatedCallbacks() = runBlocking {
        val repository = FakeUpdates()
        val model = AppUpdateViewModel(repository, { 0 }, { UpdateInstallLaunch.INSTALLER_OPENED }, this)
        model.onForeground()
        model.awaitPhase(UpdatePhase.AVAILABLE)
        assertTrue(model.state.value.prompt)
        model.dismissPrompt()
        model.onForeground()
        model.onPause()
        model.onForeground()
        model.onBackground(changingConfigurations = true)
        model.onForeground()
        assertEquals(1, repository.checks)
        assertFalse(model.state.value.prompt)
        model.onBackground()
        model.onForeground()
        model.awaitPhase(UpdatePhase.AVAILABLE)
        assertEquals(2, repository.checks)
        assertTrue(model.state.value.prompt)
        model.check()
        model.awaitPhase(UpdatePhase.AVAILABLE)
        assertEquals(3, repository.checks)
    }

    @Test fun downloadAutomaticallyStopsCaptureAndLaunchesInstaller() = runBlocking {
        val events = mutableListOf<String>()
        val repository = FakeUpdates()
        val model = AppUpdateViewModel(repository, { events += "stop-and-save"; 0 },
            { events += "install"; UpdateInstallLaunch.INSTALLER_OPENED }, this)
        model.onForeground()
        model.awaitPhase(UpdatePhase.AVAILABLE)
        model.download()
        model.download()
        model.awaitPhase(UpdatePhase.INSTALLER_OPEN)
        assertEquals(listOf("stop-and-save", "install"), events)
        assertEquals(1, repository.downloads)
        assertEquals(100, model.state.value.progress)
    }

    @Test fun pendingDataRequiresExplicitApprovalAndStopsBeforeLaunching() = runBlocking {
        val events = mutableListOf<String>()
        val model = AppUpdateViewModel(FakeUpdates(), { events += "stop-and-save"; 2 },
            { events += "install"; UpdateInstallLaunch.INSTALLER_OPENED }, this)
        model.onForeground()
        model.awaitPhase(UpdatePhase.AVAILABLE)
        model.download()
        model.awaitPhase(UpdatePhase.CONFIRM_PENDING)
        assertEquals(listOf("stop-and-save"), events)
        model.install(allowPending = true)
        model.awaitPhase(UpdatePhase.INSTALLER_OPEN)
        assertEquals(listOf("stop-and-save", "stop-and-save", "install"), events)
    }

    @Test fun backgroundDownloadWaitsWithoutStoppingCaptureUntilForeground() = runBlocking {
        val events = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val repository = FakeUpdates().apply { downloadGate = gate }
        val model = AppUpdateViewModel(repository, { events += "stop"; 0 },
            { events += "install"; UpdateInstallLaunch.INSTALLER_OPENED }, this)
        model.onForeground()
        model.awaitPhase(UpdatePhase.AVAILABLE)
        model.download()
        withTimeout(3000) { repository.downloadStarted.await() }
        model.onPause()
        model.onBackground()
        gate.complete(Unit)
        model.awaitPhase(UpdatePhase.WAITING_FOREGROUND)
        assertTrue(events.isEmpty())
        model.onForeground()
        model.awaitPhase(UpdatePhase.INSTALLER_OPEN)
        assertEquals(listOf("stop", "install"), events)
        assertEquals(1, repository.checks)
    }

    @Test fun leavingDuringSaveProtectionDefersInstallerUntilReturning() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var installed = 0
        val model = AppUpdateViewModel(FakeUpdates(), {
            started.complete(Unit); release.await(); 0
        }, { installed++; UpdateInstallLaunch.INSTALLER_OPENED }, this)
        model.onForeground()
        model.awaitPhase(UpdatePhase.AVAILABLE)
        model.download()
        withTimeout(3000) { started.await() }
        model.onPause()
        model.onBackground()
        release.complete(Unit)
        model.awaitPhase(UpdatePhase.WAITING_FOREGROUND)
        assertEquals(0, installed)
        model.onForeground()
        model.awaitPhase(UpdatePhase.INSTALLER_OPEN)
        assertEquals(1, installed)
    }

    @Test fun grantingPermissionContinuesButCancellingInstallerDoesNotLoop() = runBlocking {
        var permitted = false
        var requests = 0
        var installed = 0
        val repository = FakeUpdates()
        val model = AppUpdateViewModel(repository, { 0 }, {
            if (permitted) { installed++; UpdateInstallLaunch.INSTALLER_OPENED }
            else { requests++; UpdateInstallLaunch.PERMISSION_REQUESTED }
        }, this, canInstall = { permitted })
        model.onForeground()
        model.awaitPhase(UpdatePhase.AVAILABLE)
        model.download()
        model.awaitPhase(UpdatePhase.WAITING_PERMISSION)
        model.onPause()
        model.onBackground()
        permitted = true
        model.onForeground()
        model.awaitPhase(UpdatePhase.INSTALLER_OPEN)
        assertEquals(1, requests)
        assertEquals(1, installed)
        assertEquals(1, repository.checks)
        model.onPause() // A translucent system installer may not send ON_STOP.
        model.onForeground()
        model.awaitPhase(UpdatePhase.DOWNLOADED)
        model.onForeground()
        model.onBackground()
        model.onForeground()
        assertEquals(1, installed)
        assertFalse(model.state.value.prompt)
    }

    @Test fun deniedPermissionRequiresExplicitRetryWithoutReopeningSettings() = runBlocking {
        var requests = 0
        val model = AppUpdateViewModel(FakeUpdates(), { 0 }, {
            requests++; UpdateInstallLaunch.PERMISSION_REQUESTED
        }, this, canInstall = { false })
        model.onForeground()
        model.awaitPhase(UpdatePhase.AVAILABLE)
        model.download()
        model.awaitPhase(UpdatePhase.WAITING_PERMISSION)
        model.onPause()
        model.onForeground()
        model.awaitPhase(UpdatePhase.DOWNLOADED)
        assertEquals(1, requests)
        assertTrue(model.state.value.prompt)
        model.dismissPrompt()
        model.onBackground()
        model.onForeground()
        assertEquals(1, requests)
        model.install()
        model.awaitPhase(UpdatePhase.WAITING_PERMISSION)
        assertEquals(2, requests)
    }

    @Test fun pendingApprovalSurvivesPermissionRoundTripForTheSameAttempt() = runBlocking {
        var permitted = false
        val model = AppUpdateViewModel(FakeUpdates(), { 2 }, {
            if (permitted) UpdateInstallLaunch.INSTALLER_OPENED else UpdateInstallLaunch.PERMISSION_REQUESTED
        }, this, canInstall = { permitted })
        model.onForeground()
        model.awaitPhase(UpdatePhase.AVAILABLE)
        model.download()
        model.awaitPhase(UpdatePhase.CONFIRM_PENDING)
        model.install(allowPending = true)
        model.awaitPhase(UpdatePhase.WAITING_PERMISSION)
        model.onPause()
        model.onBackground()
        permitted = true
        model.onForeground()
        model.awaitPhase(UpdatePhase.INSTALLER_OPEN)
    }

    @Test fun cancellingPendingConfirmationKeepsFileWithoutInstallingOnReturn() = runBlocking {
        var installed = false
        val model = AppUpdateViewModel(FakeUpdates(), { 1 }, {
            installed = true; UpdateInstallLaunch.INSTALLER_OPENED
        }, this)
        model.onForeground()
        model.awaitPhase(UpdatePhase.AVAILABLE)
        model.download()
        model.awaitPhase(UpdatePhase.CONFIRM_PENDING)
        model.cancelInstall()
        model.onBackground()
        model.onForeground()
        assertEquals(UpdatePhase.DOWNLOADED, model.state.value.phase)
        assertNotNull(model.state.value.apkPath)
        assertFalse(installed)
    }

    @Test fun failedVerificationDoesNotOfferOrLaunchInstallation() = runBlocking {
        var installed = false
        val repository = FakeUpdates().apply { failDownload = true }
        val model = AppUpdateViewModel(repository, { 0 }, { installed = true; UpdateInstallLaunch.INSTALLER_OPENED }, this)
        model.onForeground()
        model.awaitPhase(UpdatePhase.AVAILABLE)
        model.download()
        model.awaitPhase(UpdatePhase.AVAILABLE)
        model.install()
        assertNull(model.state.value.apkPath)
        assertFalse(installed)
    }

    @Test fun failingToStopCaptureBlocksInstallerAndAllowsExplicitRetry() = runBlocking {
        var failStop = true
        var installed = false
        val model = AppUpdateViewModel(FakeUpdates(), { check(!failStop); 0 }, {
            installed = true; UpdateInstallLaunch.INSTALLER_OPENED
        }, this)
        model.onForeground()
        model.awaitPhase(UpdatePhase.AVAILABLE)
        model.download()
        model.awaitPhase(UpdatePhase.DOWNLOADED)
        assertFalse(installed)
        assertNotNull(model.state.value.message)
        failStop = false
        model.install()
        model.awaitPhase(UpdatePhase.INSTALLER_OPEN)
        assertTrue(installed)
    }

    @Test fun cancellingDownloadNeverLaunchesInstaller() = runBlocking {
        var installed = false
        val repository = FakeUpdates().apply { downloadGate = CompletableDeferred() }
        val model = AppUpdateViewModel(repository, { 0 }, { installed = true; UpdateInstallLaunch.INSTALLER_OPENED }, this)
        model.onForeground()
        model.awaitPhase(UpdatePhase.AVAILABLE)
        model.download()
        withTimeout(3000) { repository.downloadStarted.await() }
        model.cancelDownload()
        model.awaitPhase(UpdatePhase.AVAILABLE)
        assertNull(model.state.value.apkPath)
        assertFalse(installed)
    }
}
