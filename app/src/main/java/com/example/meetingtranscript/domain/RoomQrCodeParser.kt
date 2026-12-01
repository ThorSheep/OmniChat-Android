package com.example.meetingtranscript.domain

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** Parses data only; scanning never changes the selected server or membership. */
object RoomQrCodeParser {
    private val codePattern = Regex("^[23456789ABCDEFGHJKMNPQRSTUVWXYZ]{6}$")

    fun parse(raw: String): String? = runCatching {
        val uri = URI(raw.trim())
        if (uri.scheme != "omnichat" || uri.host != "join" || uri.rawUserInfo != null || uri.port != -1) return@runCatching null
        val codes = uri.rawQuery.orEmpty().split('&').map { it.split('=', limit = 2) }
            .filter { URLDecoder.decode(it[0], "UTF-8") == "code" }
        if (codes.size != 1) return@runCatching null
        val value = URLDecoder.decode(codes.single().getOrElse(1) { "" }, "UTF-8").trim().uppercase(Locale.ROOT)
        value.takeIf(codePattern::matches)
    }.getOrNull()
}
