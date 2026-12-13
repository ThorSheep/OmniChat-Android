package com.example.meetingtranscript.data.platform

import com.example.meetingtranscript.domain.*
import java.net.HttpURLConnection
import java.net.URL
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject

/** A cancellable multipart adapter. Only this data layer receives the access token. */
class SpeechUploadApi(
    private val profiles: ServerProfileRepository,
    private val auth: RemoteAuthRepository,
    private val outbox: SpeechAudioOutbox,
) {
    private val executor = Executors.newSingleThreadExecutor()

    suspend fun upload(record: SpeechAudioRecord): SpeechSubmitResult = auth.authorized(record.target.serverId, record.target.userId) { token ->
        val profile = profiles.list().firstOrNull { it.id == record.target.serverId } ?: throw AuthApiException("SERVER_CHANGED")
        if (normalizeServerUrl(profile.baseUrl) != record.target.baseUrl) throw AuthApiException("SERVER_CHANGED")
        require(record.sampleRate in 8000..48000)
        UUID.fromString(record.target.roomId)
        val file = outbox.audioFile(record.id)
        check(file.isFile) { "AUDIO_FILE_MISSING" }
        require(file.length() in 1..10L * 1024 * 1024 && file.length() % 2 == 0L)
        suspendCancellableCoroutine<SpeechSubmitResult> { continuation ->
            val activeConnection = AtomicReference<HttpURLConnection?>()
            val future = executor.submit {
                if (!continuation.isActive) return@submit
                try {
                    val connection = URL("${record.target.baseUrl}/rooms/${record.target.roomId}/speech").openConnection() as HttpURLConnection
                    activeConnection.set(connection)
                    if (!continuation.isActive) throw CancellationException()
                    val boundary = "OmniChat-${UUID.randomUUID()}"
                    val fields = linkedMapOf("clientMsgId" to record.id, "lang" to "zh-TW",
                        "clientTs" to record.startedAt.toString(), "format" to "pcm16",
                        "sampleRate" to record.sampleRate.toString(), "durationMs" to record.durationMs.toString())
                    val prefix = buildString {
                        fields.forEach { (name, value) -> append("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n") }
                        append("--$boundary\r\nContent-Disposition: form-data; name=\"audio\"; filename=\"speech.pcm\"\r\nContent-Type: application/octet-stream\r\n\r\n")
                    }.toByteArray(Charsets.UTF_8)
                    val suffix = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
                    connection.requestMethod = "POST"
                    connection.connectTimeout = 15_000
                    connection.readTimeout = 45_000
                    connection.instanceFollowRedirects = false
                    connection.doOutput = true
                    connection.setRequestProperty("Authorization", "Bearer $token")
                    connection.setRequestProperty("Accept", "application/json")
                    connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                    connection.setFixedLengthStreamingMode(prefix.size + file.length() + suffix.size)
                    connection.outputStream.use { output ->
                        output.write(prefix)
                        file.inputStream().use { input ->
                            val buffer = ByteArray(8192)
                            while (true) {
                                if (!continuation.isActive) throw CancellationException()
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                        }
                        output.write(suffix)
                    }
                    val status = connection.responseCode
                    val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                    val raw = stream?.use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(4096)
                        while (true) {
                            if (!continuation.isActive) throw CancellationException()
                            val count = input.read(buffer)
                            if (count < 0) break
                            check(output.size() + count <= 262_144)
                            output.write(buffer, 0, count)
                        }
                        output.toString(Charsets.UTF_8.name())
                    }.orEmpty()
                    if (status !in 200..299) {
                        val error = runCatching { JSONObject(raw) }.getOrNull()
                        throw AuthApiException(error?.optString("code")?.takeIf { it.isNotBlank() } ?: "HTTP_$status",
                            error?.optString("requestId")?.takeIf { it.isNotBlank() } ?: connection.getHeaderField("x-request-id"))
                    }
                    val json = JSONObject(raw)
                    val empty = json.getBoolean("empty")
                    val id = if (json.isNull("messageId")) null else json.getString("messageId")
                    val ts = if (json.isNull("serverTs")) null else Instant.parse(json.getString("serverTs"))
                    check(if (empty) id == null else !id.isNullOrBlank() && ts != null)
                    val result = SpeechSubmitResult(id, ts, json.getBoolean("duplicate"), json.getString("text"),
                        json.getString("lang"), empty, if (json.isNull("sttMs")) null else json.getLong("sttMs"))
                    if (continuation.isActive) continuation.resume(result)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                } finally { activeConnection.getAndSet(null)?.disconnect() }
            }
            continuation.invokeOnCancellation { runCatching { activeConnection.get()?.disconnect() }; future.cancel(true) }
        }
    }
}
