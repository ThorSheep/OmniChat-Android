package com.example.meetingtranscript.presentation

import com.example.meetingtranscript.domain.CaptureMode
import org.junit.Assert.*
import org.junit.Test

class TranscriptViewModelTest {
    @Test fun neitherModeCanBeChangedWhileTheMicrophoneIsActive() {
        val writes = mutableListOf<CaptureMode>()
        CaptureMode.entries.forEach {
            assertFalse(persistCaptureModeIfStopped(it, true) { mode -> writes += mode })
        }
        assertTrue(writes.isEmpty())
    }

    @Test fun stoppedCapturePersistsTheExplicitSelection() {
        var selected = CaptureMode.SYSTEM
        assertTrue(persistCaptureModeIfStopped(CaptureMode.SPEECH_UPLOAD, false) { selected = it })
        assertEquals(CaptureMode.SPEECH_UPLOAD, selected)
        assertTrue(persistCaptureModeIfStopped(CaptureMode.SYSTEM, false) { selected = it })
        assertEquals(CaptureMode.SYSTEM, selected)
    }

    @Test fun persistenceFailureIsNotReportedAsSuccess() {
        try {
            persistCaptureModeIfStopped(CaptureMode.SPEECH_UPLOAD, false) { error("disk failure") }
            fail("Must not accept an unsaved selection")
        } catch (_: IllegalStateException) { }
    }
}
