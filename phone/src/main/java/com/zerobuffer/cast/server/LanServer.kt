package com.zerobuffer.cast.server

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import com.zerobuffer.cast.protocol.ByteRange
import com.zerobuffer.cast.protocol.HlsRewriter
import com.zerobuffer.cast.protocol.Protocol
import com.zerobuffer.cast.protocol.SubtitleConverter
import com.zerobuffer.cast.protocol.parseRange
import com.zerobuffer.cast.util.queryUriInfo
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.request
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset

/**
 * The phone's media server on [Protocol.PHONE_PORT]:
 * - `/media/<id>/<name>`: local files with HTTP Range (206) so the TV can seek instantly.
 * - `/art/<id>/<name>`: a picture of a local file, for the TV's lists.
 * - `/proxy/<id>?u=<url>`: web streams for Chromecast, with the site's headers added and HLS playlists rewritten.
 * - `/sub/<id>.vtt`: subtitles converted to WebVTT.
 * All responses carry CORS headers, which the Chromecast web receiver requires.
 */
class LanServer(
    private val context: Context,
    private val registry: MediaRegistry,
    private val http: HttpClient,
    /** Pictures a video on this phone. */
    private val frame: suspend (Uri) -> ByteArray?,
) {
    private var server: EmbeddedServer<*, *>? = null

    fun start() {
        if (server != null) return
        server = embeddedServer(CIO, port = Protocol.PHONE_PORT, host = "0.0.0.0") { module() }.also {
            it.start(wait = false)
        }
        Log.i(TAG, "Media server listening on :${Protocol.PHONE_PORT}")
    }

    fun stop() {
        server?.stop(300, 1_000)
        server = null
    }

    private fun Application.module() {
        install(CORS) {
            anyHost()
            allowMethod(HttpMethod.Get)
            allowMethod(HttpMethod.Head)
            allowMethod(HttpMethod.Options)
            allowHeader(HttpHeaders.Range)
            allowHeader(HttpHeaders.ContentType)
            exposeHeader(HttpHeaders.ContentRange)
            exposeHeader(HttpHeaders.ContentLength)
            exposeHeader(HttpHeaders.AcceptRanges)
        }
        routing {
            get("/") { call.respondText("ZeroBuffer phone media server") }
            get("/media/{id}/{name?}") { serveLocal(call, head = false) }
            head("/media/{id}/{name?}") { serveLocal(call, head = true) }
            get("/art/{id}/{name?}") {
                val video = registry[call.parameters["id"].orEmpty()] as? MediaRegistry.LocalMedia
                val jpeg = video?.let { frame(it.uri) } ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respondBytes(jpeg, ContentType.Image.JPEG)
            }
            get("/proxy/{id}") { proxy(call) }
            get("/sub/{file}") { subtitle(call) }
        }
    }

    // ---------------------------------------------------------------- local files

    private suspend fun serveLocal(call: ApplicationCall, head: Boolean) {
        val entry = registry[call.parameters["id"].orEmpty()] as? MediaRegistry.LocalMedia
            ?: return call.respond(HttpStatusCode.NotFound)
        val total = withContext(Dispatchers.IO) { context.queryUriInfo(entry.uri).size }
        val contentType = runCatching { ContentType.parse(entry.mimeType) }.getOrDefault(ContentType.Video.MP4)

        val range = if (total >= 0) parseRange(call.request.headers[HttpHeaders.Range], total) else ByteRange.Full
        if (range is ByteRange.Unsatisfiable) {
            return call.respond(
                RangeContent(HttpStatusCode.RequestedRangeNotSatisfiable, contentType, 0, Headers.build {
                    append(HttpHeaders.ContentRange, "bytes */$total")
                }) { },
            )
        }
        val start = (range as? ByteRange.Partial)?.start ?: 0L
        val length = (range as? ByteRange.Partial)?.length ?: total.takeIf { it >= 0 }
        val status = if (range is ByteRange.Partial) HttpStatusCode.PartialContent else HttpStatusCode.OK
        val headers = Headers.build {
            append(HttpHeaders.AcceptRanges, "bytes")
            if (range is ByteRange.Partial) append(HttpHeaders.ContentRange, range.contentRange(total))
        }

        if (head) return call.respond(RangeContent(status, contentType, length, headers) { })
        // Opened before the answer starts: a file that is gone gets a clear "not found", not an answer that breaks off.
        val input = withContext(Dispatchers.IO) { runCatching { openAt(entry.uri, start) } }.getOrElse {
            Log.w(TAG, "Can't read ${entry.uri.authority ?: "the file"}: ${it.message?.take(120)}")
            return call.respond(HttpStatusCode.NotFound)
        }
        try {
            call.respond(
                RangeContent(status, contentType, length, headers) { channel ->
                    withContext(Dispatchers.IO) { copy(input, channel, length ?: Long.MAX_VALUE) }
                },
            )
        } finally {
            withContext(Dispatchers.IO + NonCancellable) { runCatching { input.close() } }
        }
    }

    /** Opens [uri] positioned at [start]; seeks in O(1) when the provider gives a real file descriptor. */
    private fun openAt(uri: Uri, start: Long): InputStream {
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (pfd != null) {
            val stream = ParcelFileDescriptor.AutoCloseInputStream(pfd)
            try {
                if (start > 0) stream.channel.position(start)
                return stream
            } catch (_: IOException) {
                stream.close() // pipe or socket: fall through to skipping
            }
        }
        val input = context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
        var remaining = start
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped <= 0) {
                if (input.read() < 0) break
                remaining--
            } else {
                remaining -= skipped
            }
        }
        return input
    }

    private suspend fun copy(input: InputStream, channel: ByteWriteChannel, limit: Long) {
        val buffer = ByteArray(256 * 1024)
        var remaining = limit
        while (remaining > 0) {
            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (n < 0) break
            channel.writeFully(buffer, 0, n)
            remaining -= n
        }
        channel.flush()
    }

    private class RangeContent(
        override val status: HttpStatusCode,
        override val contentType: ContentType,
        override val contentLength: Long?,
        override val headers: Headers,
        private val body: suspend (ByteWriteChannel) -> Unit,
    ) : OutgoingContent.WriteChannelContent() {
        override suspend fun writeTo(channel: ByteWriteChannel) = body(channel)
    }

    // ---------------------------------------------------------------- web proxy (Chromecast)

    private suspend fun proxy(call: ApplicationCall) {
        val id = call.parameters["id"].orEmpty()
        val entry = registry[id] as? MediaRegistry.RemoteMedia ?: return call.respond(HttpStatusCode.NotFound)
        val target = call.request.queryParameters["u"]
        if (target == null || !(target.startsWith("http://") || target.startsWith("https://"))) {
            return call.respond(HttpStatusCode.BadRequest)
        }
        val selfBase = "http://" + (call.request.headers[HttpHeaders.Host] ?: "127.0.0.1:${Protocol.PHONE_PORT}")

        try {
            http.prepareGet(target) {
                entry.headers.forEach { (k, v) -> header(k, v) }
                call.request.headers[HttpHeaders.Range]?.let { header(HttpHeaders.Range, it) }
            }.execute { upstream ->
                val finalUrl = upstream.request.url.toString()
                val upstreamType = upstream.headers[HttpHeaders.ContentType]
                if (upstream.status.isSuccess() && HlsRewriter.isPlaylist(finalUrl, upstreamType)) {
                    val text = upstream.bodyAsText()
                    val body = if (text.trimStart().startsWith("#EXTM3U")) {
                        HlsRewriter.rewrite(text, finalUrl) { abs -> MediaRegistry.proxyUrl(selfBase, id, abs) }
                    } else {
                        text
                    }
                    call.respondText(body, ContentType.parse("application/vnd.apple.mpegurl"), upstream.status)
                } else {
                    val channel = upstream.bodyAsChannel()
                    call.respond(
                        object : OutgoingContent.ReadChannelContent() {
                            override val status = upstream.status
                            override val contentType = upstreamType?.let { runCatching { ContentType.parse(it) }.getOrNull() }
                            override val contentLength = upstream.contentLength()
                            override val headers = Headers.build {
                                upstream.headers[HttpHeaders.ContentRange]?.let { append(HttpHeaders.ContentRange, it) }
                                upstream.headers[HttpHeaders.AcceptRanges]?.let { append(HttpHeaders.AcceptRanges, it) }
                            }
                            override fun readFrom(): ByteReadChannel = channel
                        },
                    )
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Proxy failed for $target", t)
            call.respondText("Proxy error: ${t.message}", status = HttpStatusCode.BadGateway)
        }
    }

    // ---------------------------------------------------------------- subtitles

    private suspend fun subtitle(call: ApplicationCall) {
        val id = call.parameters["file"].orEmpty().removeSuffix(".vtt")
        val text = try {
            when (val entry = registry[id]) {
                is MediaRegistry.LocalSubtitle -> withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(entry.uri)?.use { decodeText(it.readBytes()) }
                }
                is MediaRegistry.RemoteSubtitle -> http.get(entry.url) {
                    entry.headers.forEach { (k, v) -> header(k, v) }
                }.let { if (it.status.isSuccess()) it.bodyAsText() else null }
                else -> null
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Subtitle load failed", t)
            null
        } ?: return call.respond(HttpStatusCode.NotFound)
        val offset = call.request.queryParameters["offset"]?.toLongOrNull() ?: 0L
        call.respondText(SubtitleConverter.shift(SubtitleConverter.toVtt(text), offset), ContentType.parse("text/vtt; charset=utf-8"))
    }

    /** Subtitle files are often not UTF-8 (older .srt files use Windows-1252). */
    private fun decodeText(bytes: ByteArray): String {
        val utf8 = bytes.toString(Charsets.UTF_8)
        return if (utf8.contains('�')) bytes.toString(Charset.forName("windows-1252")) else utf8
    }

    companion object {
        private const val TAG = "ZbLanServer"
    }
}
