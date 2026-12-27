package com.zerobuffer.cast.subtitles

import android.content.Context
import android.net.Uri
import com.zerobuffer.cast.data.AppSettings
import com.zerobuffer.cast.protocol.OpenSubtitlesHash
import com.zerobuffer.cast.protocol.Protocol
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.io.File

@Serializable
data class SubtitleResult(
    val fileId: Long,
    val language: String,
    val release: String,
    val downloads: Int,
    val hashMatch: Boolean,
    val fileName: String,
)

class SubtitleException(message: String) : Exception(message)

/**
 * OpenSubtitles.com REST API v1 (https://opensubtitles.stoplight.io). Needs the user's own API key;
 * logging in raises the daily download quota.
 */
class OpenSubtitlesClient(private val context: Context, private val http: HttpClient) {
    private var token: String? = null
    private var tokenFor: String? = null

    /** Hash + size of a local video, for exact-file matching. */
    suspend fun hashOf(uri: Uri): Pair<String, Long>? = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                val size = pfd.statSize
                if (size < OpenSubtitlesHash.CHUNK * 2L) return@use null
                java.io.FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                    val head = java.nio.ByteBuffer.allocate(OpenSubtitlesHash.CHUNK)
                    ch.read(head, 0)
                    val tail = java.nio.ByteBuffer.allocate(OpenSubtitlesHash.CHUNK)
                    ch.read(tail, size - OpenSubtitlesHash.CHUNK)
                    OpenSubtitlesHash.compute(size, head.array(), tail.array()) to size
                }
            }
        }.getOrNull()
    }

    suspend fun search(settings: AppSettings, query: String?, movieHash: String?, season: Int? = null, episode: Int? = null): List<SubtitleResult> {
        requireKey(settings)
        val response = http.get("$BASE/subtitles") {
            auth(settings)
            // The API wants parameters alphabetically ordered and lower case.
            episode?.let { parameter("episode_number", it) }
            parameter("languages", settings.subtitleLanguages.lowercase().replace(" ", ""))
            movieHash?.let { parameter("moviehash", it) }
            parameter("order_by", "download_count")
            query?.takeIf { it.isNotBlank() }?.let { parameter("query", it.lowercase()) }
            season?.let { parameter("season_number", it) }
        }
        val root = parse(response)
        return root["data"]?.jsonArray.orEmpty().mapNotNull { item ->
            val attrs = item.jsonObject["attributes"]?.jsonObject ?: return@mapNotNull null
            val file = attrs["files"]?.jsonArray?.firstOrNull()?.jsonObject ?: return@mapNotNull null
            SubtitleResult(
                fileId = file["file_id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: return@mapNotNull null,
                language = attrs["language"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                release = attrs["release"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                downloads = attrs["download_count"]?.jsonPrimitive?.intOrNull ?: 0,
                hashMatch = attrs["moviehash_match"]?.jsonPrimitive?.booleanOrNull == true,
                fileName = file["file_name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }.sortedWith(compareByDescending<SubtitleResult> { it.hashMatch }.thenByDescending { it.downloads })
    }

    /** Downloads the subtitle into the app cache and returns a file Uri the phone server can serve. */
    suspend fun download(settings: AppSettings, result: SubtitleResult): Uri {
        requireKey(settings)
        ensureLogin(settings)
        val response = http.post("$BASE/download") {
            auth(settings)
            contentType(ContentType.Application.Json)
            setBody("""{"file_id":${result.fileId}}""")
        }
        val root = parse(response)
        val link = root["link"]?.jsonPrimitive?.contentOrNull ?: throw SubtitleException("No download link returned")
        val text = http.get(link).let {
            if (!it.status.isSuccess()) throw SubtitleException("Download failed (HTTP ${it.status.value})")
            it.bodyAsText()
        }
        val dir = File(context.cacheDir, "subtitles").apply { mkdirs() }
        val ext = result.fileName.substringAfterLast('.', "srt").lowercase().takeIf { it in setOf("srt", "vtt") } ?: "srt"
        val file = File(dir, "${result.fileId}.$ext")
        withContext(Dispatchers.IO) { file.writeText(text) }
        return Uri.fromFile(file)
    }

    private suspend fun ensureLogin(settings: AppSettings) {
        if (settings.openSubtitlesUsername.isBlank() || settings.openSubtitlesPassword.isBlank()) return
        val who = settings.openSubtitlesUsername + ":" + settings.openSubtitlesApiKey
        if (token != null && tokenFor == who) return
        val response = http.post("$BASE/login") {
            header("Api-Key", settings.openSubtitlesApiKey)
            header("User-Agent", USER_AGENT)
            header("Accept", "application/json")
            contentType(ContentType.Application.Json)
            setBody(
                buildString {
                    append("{\"username\":").append(Protocol.json.encodeToString(String.serializer(), settings.openSubtitlesUsername))
                    append(",\"password\":").append(Protocol.json.encodeToString(String.serializer(), settings.openSubtitlesPassword)).append("}")
                },
            )
        }
        val root = parse(response)
        token = root["token"]?.jsonPrimitive?.contentOrNull
        tokenFor = who
    }

    private fun HttpRequestBuilder.auth(settings: AppSettings) {
        header("Api-Key", settings.openSubtitlesApiKey)
        header("User-Agent", USER_AGENT)
        header("Accept", "application/json")
        token?.let { header("Authorization", "Bearer $it") }
    }

    private fun requireKey(settings: AppSettings) {
        if (settings.openSubtitlesApiKey.isBlank()) {
            throw SubtitleException("Add your OpenSubtitles API key in Settings first (free at opensubtitles.com → API consumers).")
        }
    }

    private suspend fun parse(response: HttpResponse): JsonObject {
        val text = response.bodyAsText()
        val obj = runCatching { Protocol.json.parseToJsonElement(text).jsonObject }.getOrNull()
        if (!response.status.isSuccess()) {
            val msg = obj?.get("message")?.jsonPrimitive?.contentOrNull
                ?: obj?.get("errors")?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull
            throw SubtitleException(
                when (response.status.value) {
                    401 -> "OpenSubtitles rejected the API key or login. Check Settings."
                    406, 429 -> msg ?: "Daily OpenSubtitles download limit reached. Log in for more, or try tomorrow."
                    else -> msg ?: "OpenSubtitles error (HTTP ${response.status.value})"
                },
            )
        }
        return obj ?: throw SubtitleException("Unexpected answer from OpenSubtitles")
    }

    companion object {
        private const val BASE = "https://api.opensubtitles.com/api/v1"
        private const val USER_AGENT = "ZeroBufferCast v1.0"
    }
}
