package com.zerobuffer.cast.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.runtime.Immutable
import com.zerobuffer.cast.playback.QueueItem
import com.zerobuffer.cast.protocol.HomeShelf
import com.zerobuffer.cast.protocol.PlayRequest
import com.zerobuffer.cast.tv.CompanionClient
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/** What can picture a video: where it was left on the TV, a frame of the file, or the page's own picture. */
@Immutable
data class ArtRef(
    val still: String? = null,
    /** The TV's still is worth asking for again when the video was watched after we got it. */
    val watchedAt: Long = 0,
    val localUri: String? = null,
    val url: String? = null,
    val page: String? = null,
) {
    val id: String get() = still ?: localUri ?: url.orEmpty()
    val isEmpty: Boolean get() = still == null && localUri == null && url == null

    companion object {
        private fun stillOf(key: String?) = key?.let { HomeShelf.stillName(PlayRequest("", "", key = it)) }

        /** With [watched], the place where it was left comes first. */
        fun of(e: WatchEntry) = ArtRef(stillOf(e.key), e.updatedAt, e.localUri, e.art, e.pageUrl)
        fun of(q: QueueItem, watchedAt: Long = 0) =
            ArtRef(if (watchedAt > 0) stillOf(q.historyKey) else null, watchedAt, q.localUri?.toString(), q.art, q.pageUrl)
        fun of(s: SavedItem) = ArtRef(null, 0, s.localUri, s.art, s.pageUrl)
        fun of(v: LocalVideo) = ArtRef(localUri = v.uri.toString())
    }
}

/** Finds and keeps pictures. Small ones only: they are shown at most as wide as the phone. */
class ArtLoader(private val context: Context, private val companion: CompanionClient, private val http: HttpClient) {
    private val memory = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }
    private val dir = File(context.cacheDir, "art").apply { mkdirs() }
    private val busy = Semaphore(4)
    private val failed = HashMap<String, Long>()

    /** For the first frame: what is already in memory. */
    fun peek(ref: ArtRef): Bitmap? = listOfNotNull(ref.still, ref.localUri, ref.url).firstNotNullOfOrNull { memory.get(it) }

    suspend fun load(ref: ArtRef): Bitmap? = busy.withPermit {
        withContext(Dispatchers.IO) {
            try {
                ref.still?.let { still(it, ref.watchedAt) }
                    ?: ref.localUri?.let { once(it) { frameOf(Uri.parse(it)) } }
                    ?: ref.url?.let { url -> once(url) { download(url, ref.page) } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
        }
    }

    private suspend fun still(name: String, watchedAt: Long): Bitmap? {
        val file = File(dir, "tv-$name")
        val fresh = file.exists() && watchedAt <= file.lastModified() + 20_000
        if (!fresh && !hasFailed(name)) {
            val bytes = companion.fetchStill(name)
            if (bytes != null) {
                file.writeBytes(bytes)
                memory.remove(name)
            } else if (!file.exists()) {
                failed[name] = System.currentTimeMillis()
            }
        }
        memory.get(name)?.let { return it }
        return file.takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }?.also { memory.put(name, it) }
    }

    /** From memory, then disk, then [make]. */
    private suspend fun once(id: String, make: suspend () -> Bitmap?): Bitmap? {
        memory.get(id)?.let { return it }
        val file = File(dir, hash(id))
        val stored = file.takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
        if (stored != null) return stored.also { memory.put(id, it) }
        if (hasFailed(id)) return null
        val made = make()
        if (made == null) {
            failed[id] = System.currentTimeMillis()
            return null
        }
        file.outputStream().use { made.compress(Bitmap.CompressFormat.JPEG, 84, it) }
        memory.put(id, made)
        trim()
        return made
    }

    private fun hasFailed(id: String) = System.currentTimeMillis() - (failed[id] ?: 0) < 60_000

    private fun frameOf(uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= 29) runCatching { return context.contentResolver.loadThumbnail(uri, Size(WIDTH, WIDTH * 9 / 16), null) }
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(context, uri)
            val length = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            val at = (length * 1000 / 8).coerceAtMost(120_000_000) // past the logos
            if (Build.VERSION.SDK_INT >= 27) reader.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, WIDTH, WIDTH * 9 / 16)
            else reader.getFrameAtTime(at)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { reader.release() }
        }
    }

    private suspend fun download(url: String, page: String?): Bitmap? {
        if (!url.startsWith("http")) return null
        val response = http.get(url) {
            page?.takeIf { it.startsWith("http") }?.let { header(HttpHeaders.Referrer, it) }
            timeout { requestTimeoutMillis = 10_000 }
        }
        if (!response.status.isSuccess() || (response.contentLength() ?: 0) > 8_000_000) return null
        val bytes = response.readRawBytes()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth < 120 || bounds.outHeight < 68) return null // an icon, not a picture
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= WIDTH) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** A frame of a video on this phone, for the TV's lists. */
    suspend fun jpegOf(uri: Uri): ByteArray? = load(ArtRef(localUri = uri.toString()))?.let { bitmap ->
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()
    }

    private fun trim() {
        val files = dir.listFiles().orEmpty()
        if (files.size > 500) files.sortedBy { it.lastModified() }.take(files.size - 400).forEach { it.delete() }
    }

    private fun hash(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

    private companion object {
        const val WIDTH = 640
    }
}
