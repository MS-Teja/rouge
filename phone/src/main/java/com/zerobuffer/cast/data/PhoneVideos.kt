package com.zerobuffer.cast.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class LocalVideo(
    val uri: Uri,
    val name: String,
    val size: Long,
    val mimeType: String,
    val durationMs: Long = 0,
    val folder: String = "",
    val addedAt: Long = 0,
)

/** The videos on this phone, newest first, kept up to date while the app runs. */
class PhoneVideos(private val context: Context, private val scope: CoroutineScope) {
    private val _videos = MutableStateFlow<List<LocalVideo>?>(null)
    /** Null until they have been read, or when the permission is missing. */
    val videos: StateFlow<List<LocalVideo>?> = _videos.asStateFlow()

    private var job: Job? = null
    private var watching = false

    val permissions: Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    /** With "selected videos only" (Android 14) the second permission is granted without the first. */
    val allowed: Boolean get() = permissions.any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    val onlySome: Boolean get() = Build.VERSION.SDK_INT >= 34 && allowed &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED

    fun refresh() {
        if (!allowed) {
            _videos.value = null
            return
        }
        if (!watching) {
            watching = true
            context.contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
        }
        job?.cancel()
        job = scope.launch { _videos.value = withContext(Dispatchers.IO) { runCatching { query() }.getOrDefault(emptyList()) } }
    }

    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            job?.cancel()
            job = scope.launch {
                delay(800) // a copy in progress reports many changes
                refresh()
            }
        }
    }

    private fun query(): List<LocalVideo> {
        val columns = arrayOf(
            MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.SIZE, MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.DURATION, MediaStore.Video.Media.BUCKET_DISPLAY_NAME, MediaStore.Video.Media.DATE_ADDED,
        )
        val out = ArrayList<LocalVideo>()
        context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, columns, null, null, "${MediaStore.Video.Media.DATE_ADDED} DESC",
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                out += LocalVideo(
                    ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c.getLong(0)), name, c.getLong(2),
                    c.getString(3) ?: "video/mp4", c.getLong(4), c.getString(5).orEmpty(), c.getLong(6) * 1000,
                )
            }
        }
        return out
    }

    /** The lasting entry for a video that another app shared only for now. */
    fun match(name: String, size: Long): LocalVideo? = _videos.value?.firstOrNull { it.size == size && size > 0 && it.name == name }
}
