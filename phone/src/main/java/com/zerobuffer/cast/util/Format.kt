package com.zerobuffer.cast.util

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns

fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

fun formatSize(bytes: Long): String = when {
    bytes < 0 -> ""
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.0f MB".format(bytes / (1L shl 20).toDouble())
    else -> "%.0f KB".format(bytes / 1024.0)
}

data class UriInfo(val name: String, val size: Long)

fun Context.queryUriInfo(uri: Uri): UriInfo {
    var name: String? = null
    var size = -1L
    runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val si = c.getColumnIndex(OpenableColumns.SIZE)
                if (ni >= 0) name = c.getString(ni)
                if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
            }
        }
    }
    if (size < 0) {
        size = runCatching { contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: -1L
    }
    var finalName = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "video"
    // The system photo picker may hide real file names (just an id); show the date instead.
    if (finalName.substringBeforeLast('.').all { it.isDigit() }) {
        val taken = runCatching {
            contentResolver.query(uri, arrayOf("date_taken_millis"), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        }.getOrNull()
        val ext = finalName.substringAfterLast('.', "")
        val label = taken?.let { java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it)) } ?: "#${finalName.substringBeforeLast('.')}"
        finalName = "Video $label" + if (ext.isNotEmpty() && ext != finalName) ".$ext" else ""
    }
    return UriInfo(finalName, size)
}
