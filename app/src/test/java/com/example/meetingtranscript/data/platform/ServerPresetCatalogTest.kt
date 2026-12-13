package com.example.meetingtranscript.data.platform

import com.example.meetingtranscript.domain.ServerPreset
import com.example.meetingtranscript.domain.ServerPresetSource
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ServerPresetCatalogTest {
    // Fake codec exercises fallback/cache behavior without Android's JSON runtime or network.
    private class Storage {
        var bundled = "bundled"
        var cache: String? = null
        var remote = "remote"
        var offline = false
        var writable = true
        var writes = 0
        val diagnostics = mutableListOf<String>()
        fun catalog(fetch: (suspend () -> String)? = null) = ServerPresetCatalog(
            readBundled = { bundled }, readCache = { cache },
            writeCache = { raw -> writes++; if (writable) { cache = raw; true } else false },
            fetchRemote = fetch ?: { if (offline) throw IOException("offline"); remote },
            parse = { raw ->
                require(raw in setOf("bundled", "cache", "remote", "empty"))
                if (raw == "empty") emptyList()
                else listOf(ServerPreset(raw, normalizeServerUrl("https://$raw.invalid/")))
            }, diagnostic = { diagnostics += it },
        )
    }

    @Test fun localUsesCacheThenBundledWithoutFetching() = runBlocking {
        val storage = Storage().apply { cache = "cache" }
        val catalog = storage.catalog { error("local must not fetch") }
        assertEquals(ServerPresetSource.CACHE, catalog.local().source)
        storage.cache = "corrupt"
        val fallback = catalog.local()
        assertEquals(ServerPresetSource.BUNDLED, fallback.source)
        assertEquals("bundled", fallback.entries.single().name)
        assertEquals(0, storage.writes)
    }

    @Test fun validRemoteSurvivesRepositoryRecreationAsCache() = runBlocking {
        val storage = Storage()
        val updated = storage.catalog().refresh()
        assertEquals(ServerPresetSource.REMOTE, updated.source)
        assertEquals("remote", updated.entries.single().name)
        assertEquals("remote", storage.cache)
        val restored = storage.catalog { error("offline") }.local()
        assertEquals(ServerPresetSource.CACHE, restored.source)
        assertEquals(updated.entries, restored.entries)
    }

    @Test fun networkAndValidationFailureNeverOverwriteLastGoodCache() = runBlocking {
        val storage = Storage().apply { cache = "cache" }
        for (offline in listOf(true, false)) {
            storage.offline = offline
            storage.remote = "invalid remote JSON or entry"
            val result = storage.catalog().refresh()
            assertEquals(ServerPresetSource.CACHE, result.source)
            assertEquals("cache", result.entries.single().name)
            assertNotNull(result.notice)
            assertEquals("cache", storage.cache)
            assertEquals(0, storage.writes)
        }
    }

    @Test fun firstOfflineLaunchUsesBundledAndAllInvalidDataLeavesManualEntryAvailable() = runBlocking {
        val storage = Storage().apply { offline = true }
        assertEquals(ServerPresetSource.BUNDLED, storage.catalog().refresh().source)
        storage.bundled = "corrupt"
        storage.cache = "corrupt"
        val result = storage.catalog().refresh()
        assertEquals(ServerPresetSource.UNAVAILABLE, result.source)
        assertTrue(result.entries.isEmpty())
        assertNotNull(result.notice)
    }

    @Test fun emptyRemoteListIsValidAndReplacesOldCache() = runBlocking {
        val storage = Storage().apply { cache = "cache"; remote = "empty" }
        assertTrue(storage.catalog().refresh().entries.isEmpty())
        assertEquals("empty", storage.cache)
        assertTrue(storage.catalog().local().entries.isEmpty())
    }

    @Test fun cacheWriteFailureStillDisplaysValidRemoteWithoutDestroyingOldCache() = runBlocking {
        val storage = Storage().apply { cache = "cache"; writable = false }
        val result = storage.catalog().refresh()
        assertEquals(ServerPresetSource.REMOTE, result.source)
        assertEquals("remote", result.entries.single().name)
        assertNotNull(result.notice)
        assertEquals("cache", storage.cache)
    }

    @Test fun cancellationDoesNotTurnIntoFallbackOrWriteCache() = runBlocking {
        val storage = Storage().apply { cache = "cache" }
        try {
            storage.catalog { throw CancellationException("cancelled") }.refresh()
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { }
        assertEquals(0, storage.writes)
        assertTrue(storage.diagnostics.isEmpty())
    }

    @Test fun presetUrlsUseExistingHttpsValidation() {
        assertEquals("https://api.invalid", normalizeServerUrl(" https://api.invalid/ "))
        for (url in listOf("http://api.invalid", "https://user:pass@api.invalid", "https://api.invalid?token=x", "https://api.invalid/#x")) {
            try { normalizeServerUrl(url); fail("Invalid preset URL must be rejected") }
            catch (_: IllegalArgumentException) { }
        }
    }
}
