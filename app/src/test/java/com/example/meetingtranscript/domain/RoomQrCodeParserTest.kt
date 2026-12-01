package com.example.meetingtranscript.domain

import org.junit.Assert.*
import org.junit.Test

class RoomQrCodeParserTest {
    @Test fun acceptsDocumentedCodesAndUnknownParameters() {
        assertEquals("76EE9H", RoomQrCodeParser.parse("omnichat://join?code=76EE9H"))
        assertEquals("76EE9H", RoomQrCodeParser.parse("  omnichat://join?code=76ee9h&v=2  "))
        assertEquals("76EE9H", RoomQrCodeParser.parse("omnichat://join?code=%2076ee9h%20"))
    }

    @Test fun rejectsUnrelatedMalformedAndAmbiguousInputs() {
        for (raw in listOf("omnichat://join?code=0O1IL2", "omnichat://join?code=ABC", "https://example.com",
            "omnichat://other?code=76EE9H", "omnichat://join", "omnichat://join?code=%ZZ",
            "omnichat://join?code=76EE9H&code=AB2345", "omnichat://person@join?code=76EE9H")) {
            assertNull(raw, RoomQrCodeParser.parse(raw))
        }
    }
}
