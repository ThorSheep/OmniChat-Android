package com.example.meetingtranscript.presentation

import com.example.meetingtranscript.data.platform.ServerProfileSettings
import com.example.meetingtranscript.domain.*
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class AccountViewModelTest {
    private class FakeProfiles : ServerProfileSettings {
        var selected: String? = "a"
        val entries = linkedMapOf("a" to ServerProfile("a", "測試一", "https://a.invalid"),
            "b" to ServerProfile("b", "測試二", "https://b.invalid"))
        var deleteError: Exception? = null
        override suspend fun list() = entries.values.toList()
        override suspend fun save(profile: ServerProfile) { entries[profile.id] = profile }
        override suspend fun delete(profileId: String) {
            deleteError?.let { throw it }
            entries.remove(profileId)
            if (selected == profileId) selected = null
        }
        override fun selectedId() = selected
        override fun select(id: String?) { selected = id }
    }
    private class FakeAuth : AuthRepository {
        override suspend fun register(serverId: String, email: String, password: String, displayName: String): AuthenticatedUser = error("Not used by server-selection test")
        override suspend fun rename(serverId: String, displayName: String): AuthState = error("Not used by server-selection test")
        override suspend fun changePassword(serverId: String, currentPassword: String, newPassword: String) = error("Not used by server-selection test")
        val restores = mutableListOf<String>()
        val forgotten = mutableListOf<String>()
        val logouts = mutableListOf<String>()
        val states = mutableMapOf<String, AuthState>()
        var restoreError: Exception? = null
        var logoutError: Exception? = null
        var forgetError: Exception? = null
        override suspend fun current(serverId: String): AuthState {
            restores += serverId
            restoreError?.let { throw it }
            return states[serverId] ?: AuthState.SignedOut
        }
        override suspend fun login(serverId: String, email: String, password: String): AuthState = AuthState.SignedOut
        override suspend fun refresh(serverId: String): AuthState = AuthState.SignedOut
        override suspend fun logout(serverId: String) {
            logouts += serverId
            logoutError?.let { throw it }
            states.remove(serverId)
        }
        override suspend fun forgetLocal(serverId: String) {
            forgetError?.let { throw it }
            forgotten += serverId
            states.remove(serverId)
        }
    }

    @Test fun selectingServerRestoresOnlyItsOwnAccount() = runBlocking {
        val profiles = FakeProfiles()
        val auth = FakeAuth()
        val model = AccountViewModel(profiles, auth, this)
        withTimeout(3000) { model.state.first { !it.busy } }
        assertEquals("a", model.state.value.selectedId)
        model.select("b")
        withTimeout(3000) { model.state.first { !it.busy && it.selectedId == "b" } }
        assertEquals(listOf("a", "b"), auth.restores)
        assertEquals("b", profiles.selected)
    }

    private suspend fun AccountViewModel.awaitIdle() {
        withTimeout(3000) { state.first { !it.busy } }
    }

    @Test fun localRemovalWorksAfterFailedRestoreWithoutCallingServerAgain() = runBlocking {
        val profiles = FakeProfiles()
        val auth = FakeAuth().apply { restoreError = IOException("endpoint expired") }
        var stopped = 0
        val model = AccountViewModel(profiles, auth, this, beforeChange = { stopped++; 0 })
        model.awaitIdle()
        model.remove(profiles.entries.getValue("a"), localOnly = true)
        model.awaitIdle()
        assertEquals(1, stopped)
        assertEquals(listOf("a"), auth.restores)
        assertTrue(auth.logouts.isEmpty())
        assertEquals(listOf("a"), auth.forgotten)
        assertEquals(listOf("b"), model.state.value.profiles.map { it.id })
        assertNull(profiles.selected)
        assertNull(model.state.value.selectedId)
        assertEquals(AuthState.SignedOut, model.state.value.auth)
        assertTrue(model.state.value.message.orEmpty().contains("無法確認遠端已登出"))
    }

    @Test fun removingAnotherServerDoesNotPauseOrRestoreCurrentDiscussion() = runBlocking {
        val profiles = FakeProfiles()
        val activeSession = signedIn("a")
        val auth = FakeAuth().apply { states["a"] = activeSession; states["b"] = signedIn("b") }
        var stopped = 0
        var resumed = 0
        val model = AccountViewModel(profiles, auth, this, beforeChange = { stopped++; 3 }, resumeSession = { resumed++ })
        model.awaitIdle()
        model.remove(profiles.entries.getValue("b"), localOnly = true)
        model.awaitIdle()
        assertEquals(0, stopped)
        assertEquals(0, resumed)
        assertNull(model.state.value.pendingChangeCount)
        assertEquals("a", model.state.value.selectedId)
        assertEquals(activeSession, model.state.value.auth)
        assertEquals(activeSession, auth.states["a"])
        assertEquals(listOf("a"), auth.restores)
        assertTrue(auth.logouts.isEmpty())
        assertEquals(listOf("b"), auth.forgotten)
    }

    @Test fun pendingTextRequiresConfirmationAndCancellationKeepsTheProfile() = runBlocking {
        val profiles = FakeProfiles()
        val auth = FakeAuth().apply { states["a"] = signedIn("a") }
        var stopped = 0
        var resumed = 0
        val model = AccountViewModel(profiles, auth, this,
            beforeChange = { stopped++; 2 }, resumeSession = { resumed++ })
        model.awaitIdle()
        val original = profiles.entries.getValue("a")
        model.remove(original, localOnly = true)
        model.awaitIdle()
        assertEquals(2, model.state.value.pendingChangeCount)
        assertTrue(auth.forgotten.isEmpty())
        assertNotNull(profiles.entries["a"])
        model.cancelChange()
        assertNull(model.state.value.pendingChangeCount)
        assertEquals(1, resumed)
        assertNotNull(profiles.entries["a"])
        model.remove(original, localOnly = true)
        model.awaitIdle()
        model.confirmChange()
        model.awaitIdle()
        assertEquals(2, stopped)
        assertNull(profiles.entries["a"])
        assertEquals(listOf("a"), auth.forgotten)
        assertTrue(auth.logouts.isEmpty())
    }

    @Test fun failedRemoteLogoutKeepsProfileUntilExplicitLocalRemoval() = runBlocking {
        val profiles = FakeProfiles()
        val auth = FakeAuth().apply { states["a"] = signedIn("a"); logoutError = IOException("offline") }
        val model = AccountViewModel(profiles, auth, this)
        model.awaitIdle()
        val original = profiles.entries.getValue("a")
        model.remove(original)
        model.awaitIdle()
        assertNotNull(profiles.entries["a"])
        assertTrue(model.state.value.auth is AuthState.SignedIn)
        assertTrue(auth.forgotten.isEmpty())
        assertNotNull(model.state.value.message)
        model.remove(original, localOnly = true)
        model.awaitIdle()
        assertNull(profiles.entries["a"])
        assertEquals(listOf("a"), auth.logouts)
        assertEquals(listOf("a"), auth.forgotten)
    }

    @Test fun normalRemovalStillLogsOutWithoutRestoringTheRemovedEndpoint() = runBlocking {
        val profiles = FakeProfiles()
        val auth = FakeAuth().apply { states["a"] = signedIn("a") }
        val model = AccountViewModel(profiles, auth, this)
        model.awaitIdle()
        model.remove(profiles.entries.getValue("a"))
        model.awaitIdle()
        assertEquals(listOf("a"), auth.logouts)
        assertTrue(auth.forgotten.isEmpty())
        assertEquals(listOf("a"), auth.restores)
        assertNull(model.state.value.selectedId)
        assertNull(profiles.entries["a"])
        assertEquals(AuthState.SignedOut, model.state.value.auth)
    }

    @Test fun credentialStorageFailureDoesNotRemoveProfileOrReportSuccess() = runBlocking {
        val profiles = FakeProfiles()
        val auth = FakeAuth().apply { states["a"] = signedIn("a"); forgetError = IllegalStateException("storage failed") }
        val model = AccountViewModel(profiles, auth, this)
        model.awaitIdle()
        model.remove(profiles.entries.getValue("a"), localOnly = true)
        model.awaitIdle()
        assertNotNull(profiles.entries["a"])
        assertEquals("a", model.state.value.selectedId)
        assertTrue(model.state.value.auth is AuthState.SignedIn)
        assertTrue(auth.forgotten.isEmpty())
        assertEquals("storage failed", model.state.value.message)
    }

    @Test fun failedProfileDeletionReflectsAlreadyClearedCredentialsAndCanRetry() = runBlocking {
        val profiles = FakeProfiles().apply { deleteError = IOException("storage unavailable") }
        val auth = FakeAuth().apply { states["a"] = signedIn("a") }
        val model = AccountViewModel(profiles, auth, this)
        model.awaitIdle()
        val original = profiles.entries.getValue("a")
        model.remove(original, localOnly = true)
        model.awaitIdle()
        assertNotNull(profiles.entries["a"])
        assertEquals("a", model.state.value.selectedId)
        assertEquals(AuthState.SignedOut, model.state.value.auth)
        profiles.deleteError = null
        model.remove(original, localOnly = true)
        model.awaitIdle()
        assertNull(model.state.value.selectedId)
        assertNull(profiles.entries["a"])
    }

    @Test fun saveProtectionFailurePreventsRemoval() = runBlocking {
        val profiles = FakeProfiles()
        val auth = FakeAuth()
        val model = AccountViewModel(profiles, auth, this, beforeChange = { error("save failed") })
        model.awaitIdle()
        model.remove(profiles.entries.getValue("a"), localOnly = true)
        model.awaitIdle()
        assertNotNull(profiles.entries["a"])
        assertTrue(auth.forgotten.isEmpty())
        assertTrue(auth.logouts.isEmpty())
    }

    @Test fun presetRefreshShowsFallbackAndDoesNotBlockAccountSelectionOrMutateProfiles() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var fetches = 0
        val cached = ServerPresetSnapshot(listOf(ServerPreset("快取", "https://cached.invalid")), ServerPresetSource.CACHE)
        val remote = ServerPresetSnapshot(listOf(ServerPreset("新清單", "https://new.invalid")), ServerPresetSource.REMOTE)
        val catalog = object : ServerPresetRepository {
            override suspend fun local() = cached
            override suspend fun refresh(): ServerPresetSnapshot {
                fetches++
                entered.complete(Unit)
                release.await()
                return remote
            }
        }
        val profiles = FakeProfiles()
        val originalProfiles = profiles.entries.toMap()
        val auth = FakeAuth().apply { states["b"] = signedIn("b") }
        val model = AccountViewModel(profiles, auth, this, presets = catalog)
        model.awaitIdle()
        model.refreshServerPresets()
        withTimeout(3000) { entered.await() }
        assertEquals(cached, model.serverPresets.value.snapshot)
        assertTrue(model.serverPresets.value.loading)
        assertFalse(model.state.value.busy)
        model.refreshServerPresets()
        assertEquals(1, fetches)
        model.select("b")
        model.awaitIdle()
        assertEquals("b", model.state.value.selectedId)
        release.complete(Unit)
        withTimeout(3000) { model.serverPresets.first { !it.loading } }
        assertEquals(remote, model.serverPresets.value.snapshot)
        assertEquals(originalProfiles, profiles.entries)
        assertEquals(auth.states["b"], model.state.value.auth)
        assertEquals(listOf("a", "b"), auth.restores)
        assertTrue(auth.logouts.isEmpty())
        assertTrue(auth.forgotten.isEmpty())
    }

    @Test fun failedPresetRefreshRetainsFallbackAndCanBeRetriedWithoutAccountError() = runBlocking {
        var failRefresh = true
        val fallback = ServerPresetSnapshot(emptyList(), ServerPresetSource.BUNDLED)
        val catalog = object : ServerPresetRepository {
            override suspend fun local() = fallback
            override suspend fun refresh(): ServerPresetSnapshot {
                if (failRefresh) throw IOException("offline")
                return ServerPresetSnapshot(listOf(ServerPreset("遠端", "https://new.invalid")), ServerPresetSource.REMOTE)
            }
        }
        val model = AccountViewModel(FakeProfiles(), FakeAuth(), this, presets = catalog)
        model.awaitIdle()
        model.refreshServerPresets()
        withTimeout(3000) { model.serverPresets.first { !it.loading } }
        assertEquals(fallback, model.serverPresets.value.snapshot)
        assertNotNull(model.serverPresets.value.error)
        assertNull(model.state.value.message)
        failRefresh = false
        model.refreshServerPresets()
        withTimeout(3000) { model.serverPresets.first { !it.loading } }
        assertEquals(ServerPresetSource.REMOTE, model.serverPresets.value.snapshot?.source)
        assertNull(model.serverPresets.value.error)
    }

    private fun signedIn(serverId: String) = AuthState.SignedIn(serverId,
        AuthenticatedUser("user-$serverId", "test@example.invalid", "測試", UserRole.STUDENT, AccountStatus.ACTIVE, Instant.EPOCH),
        Instant.now().plusSeconds(900))
}
