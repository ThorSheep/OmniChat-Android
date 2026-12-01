package com.example.meetingtranscript.domain

import org.junit.Assert.*
import org.junit.Test

class AppUpdateRulesTest {
    @Test fun comparesVersionsNumerically() {
        assertTrue(AppUpdateRules.compare("v0.1.10", "0.1.9") > 0)
        assertTrue(AppUpdateRules.compare("v1.0.0", "0.9.99") > 0)
        assertEquals(0, AppUpdateRules.compare("v0.1.2", "0.1.2"))
        assertNull(AppUpdateRules.version("v0.1.2-other"))
    }

    @Test fun ignoresOldDraftIncompleteAndUnpublishedReleases() {
        assertTrue(AppUpdateRules.eligible("0.1.2", "v0.1.3", false, true, true))
        assertFalse(AppUpdateRules.eligible("0.1.2", "v0.1.1", false, true, true))
        assertFalse(AppUpdateRules.eligible("0.1.2", "v0.1.2", false, true, true))
        assertFalse(AppUpdateRules.eligible("0.1.2", "v0.1.3", true, true, true))
        assertFalse(AppUpdateRules.eligible("0.1.2", "v0.1.3", false, false, true))
        assertFalse(AppUpdateRules.eligible("0.1.2", "v0.1.3", false, true, false))
    }

    @Test fun requiresExactSingleChecksumEntry() {
        val hash = "a".repeat(64)
        assertEquals(hash, AppUpdateRules.checksum("$hash  app.apk\n${"b".repeat(64)}  other.apk", "app.apk"))
        assertThrows(IllegalArgumentException::class.java) { AppUpdateRules.checksum("$hash  other.apk", "app.apk") }
        assertThrows(IllegalArgumentException::class.java) { AppUpdateRules.checksum("$hash  app.apk\n$hash  app.apk", "app.apk") }
        assertThrows(IllegalArgumentException::class.java) { AppUpdateRules.checksum("broken  app.apk", "app.apk") }
    }
}
