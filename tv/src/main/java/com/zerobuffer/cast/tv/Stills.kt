package com.zerobuffer.cast.tv

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.SurfaceView
import com.zerobuffer.cast.protocol.HomeShelf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/** One JPEG per video, for the lists on the TV, the home screen and the phone. All disk and bitmap work runs on [io], one job at a time. */
object Stills {
    private const val TAG = "ZbStills"
    private const val WIDTH = 640
    private const val HEIGHT = 360
    private const val QUALITY = 80

    val io = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val main = Handler(Looper.getMainLooper())

    private fun dir(context: Context) = File(context.filesDir, "stills")

    fun file(context: Context, name: String) = File(dir(context), "$name.jpg")

    /** Main thread. Copies the frame on [view] now; checks and saves it in the background. */
    fun capture(view: SurfaceView, name: String) {
        if (view.width <= 0 || view.height <= 0 || !view.holder.surface.isValid) return
        // Fit in 640x360 without stretching: the surface has the video's own shape.
        val scale = minOf(WIDTH.toFloat() / view.width, HEIGHT.toFloat() / view.height)
        val bitmap = Bitmap.createBitmap(
            (view.width * scale).toInt().coerceAtLeast(1),
            (view.height * scale).toInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        val context = view.context.applicationContext // the callback must not keep the activity alive
        try {
            PixelCopy.request(view, bitmap, { result ->
                if (result == PixelCopy.SUCCESS) io.launch { save(context, name, bitmap) } else bitmap.recycle()
            }, main)
        } catch (e: IllegalArgumentException) { // the surface went away
            bitmap.recycle()
        }
    }

    private fun save(context: Context, name: String, bitmap: Bitmap) {
        try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            if (HomeShelf.isMostlyBlack(pixels)) return // keep the previous still
            dir(context).mkdirs()
            // Written aside and renamed, so a reader never sees half a picture.
            val part = File(dir(context), "$name.part")
            val written = part.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
            if (written && part.renameTo(file(context, name))) main.post {
                Pictures.forget(name)
                ShelfChanges.schedule()
            } else part.delete()
        } catch (e: Exception) {
            Log.w(TAG, "Could not save a still", e)
        } finally {
            bitmap.recycle()
        }
    }

    /** On [io]. Deletes the stills of videos that are gone. */
    fun prune(context: Context, keep: Set<String>) {
        listOf(dir(context), Pictures.dir(context)).forEach { folder ->
            folder.listFiles()?.forEach { if (it.name.substringBeforeLast('.') !in keep) it.delete() }
        }
    }
}
