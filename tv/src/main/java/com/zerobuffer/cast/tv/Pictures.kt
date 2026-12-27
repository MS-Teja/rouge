package com.zerobuffer.cast.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import com.zerobuffer.cast.protocol.HomeShelf
import com.zerobuffer.cast.protocol.PlayRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** The picture of a video: a frame kept from watching it here, or else the one its page or the phone offers. */
object Pictures {
    private const val TAG = "ZbPictures"
    private const val WIDTH = 640
    private const val HEIGHT = 360
    private const val MAX_BYTES = 6 * 1024 * 1024
    private const val RETRY_MS = 5 * 60_000L

    private val work = Dispatchers.IO.limitedParallelism(2)
    private val cache = object : LruCache<String, Bitmap>(10 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val missing = ConcurrentHashMap<String, Long>()

    fun dir(context: Context) = File(context.filesDir, "art")

    /** The file that pictures a video, or one that doesn't exist: a frame kept from watching comes first. */
    fun fileFor(context: Context, name: String): File = Stills.file(context, name).takeIf { it.isFile } ?: File(dir(context), "$name.jpg")

    /** Main thread. What is in memory already. */
    fun peek(request: PlayRequest): Bitmap? = cache.get(HomeShelf.stillName(request))

    suspend fun load(context: Context, request: PlayRequest): Bitmap? {
        val app = context.applicationContext
        return withContext(work) {
            val name = HomeShelf.stillName(request)
            cache.get(name)?.let { return@withContext it }
            val file = fileFor(app, name).takeIf { it.isFile }
            val bitmap = file?.let(::decode) ?: download(app, name, request.art)
            bitmap?.also { cache.put(name, it) }
        }
    }

    /** There is a newer picture. */
    fun forget(name: String) {
        cache.remove(name)
    }

    private fun decode(file: File): Bitmap? = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })

    private fun download(context: Context, name: String, address: String?): Bitmap? {
        if (address == null || !address.startsWith("http")) return null
        val now = SystemClock.elapsedRealtime()
        missing[name]?.let { if (now - it < RETRY_MS) return null }
        try {
            val bytes = fetch(address)
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
            if (size.outWidth < 80 || size.outHeight < 45) throw IllegalArgumentException("not a picture")
            var sample = 1
            while (size.outWidth / (sample * 2) >= WIDTH && size.outHeight / (sample * 2) >= HEIGHT) sample *= 2
            val bitmap = BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.RGB_565 },
            ) ?: throw IllegalArgumentException("unreadable")
            dir(context).mkdirs()
            val part = File(dir(context), "$name.part")
            val ok = part.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            if (!ok || !part.renameTo(File(dir(context), "$name.jpg"))) part.delete()
            missing.remove(name)
            ShelfChanges.schedule() // the home screen shows it too
            return bitmap
        } catch (e: Exception) {
            Log.i(TAG, "No picture: ${e.message?.take(80)}")
            missing[name] = now
            return null
        }
    }

    private fun fetch(address: String): ByteArray {
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 8_000
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36")
            if (connection.responseCode != 200) throw IllegalStateException("HTTP ${connection.responseCode}")
            val out = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > MAX_BYTES) throw IllegalStateException("too big")
                }
            }
            return out.toByteArray()
        } finally {
            connection.disconnect()
        }
    }
}
