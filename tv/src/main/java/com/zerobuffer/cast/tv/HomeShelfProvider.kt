package com.zerobuffer.cast.tv

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import com.zerobuffer.cast.protocol.HomeShelf
import com.zerobuffer.cast.protocol.PlayRequest
import com.zerobuffer.cast.protocol.Playlist
import com.zerobuffer.cast.protocol.SavedVideo
import com.zerobuffer.cast.protocol.WatchMark
import java.io.FileNotFoundException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * Read-only: what to continue, the next episodes and the queue, for the home screen app. This is private watch history: only
 * that app (signed like this one) and this app itself may read it.
 *
 * content://com.zerobuffer.cast.tv.home/shelf and .../image/<id>
 */
class HomeShelfProvider : ContentProvider() {
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(): Boolean = true // PlayerHub is loaded on the first request, not at process start

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val context = checkCaller()
        if (uri.pathSegments != listOf("shelf")) return null
        // This TV's cleaner force-stops apps that only answered a question, and Android then won't start them at
        // boot either: phones would no longer find the TV. The running service is left alone.
        ReceiverService.start(context)
        val lists = lists(context) ?: return null // null, not empty: "ask again", not "nothing there"
        val cursor = MatrixCursor(COLUMNS)
        rows(context, lists).forEach { row ->
            val stamp = row.still?.let { Pictures.fileFor(context, it).lastModified() } ?: 0L
            // The version changes with the picture, so the home screen never shows a cached old one.
            val image = if (stamp == 0L) null else "content://$AUTHORITY/image/${row.id}?v=$stamp"
            cursor.addRow(
                arrayOf<Any?>(row.id, row.kind.wire, row.title, row.subtitle, row.progress, image, playIntent(context, row.id)),
            )
        }
        cursor.setNotificationUri(context.contentResolver, SHELF_URI)
        return cursor
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val context = checkCaller()
        if (mode != "r") throw SecurityException("Read only")
        val path = uri.pathSegments
        if (path.size != 2 || path[0] != "image") throw FileNotFoundException("No such file")
        val lists = lists(context) ?: throw FileNotFoundException("Busy")
        // The id is only ever compared, never used as a file name.
        val still = rows(context, lists).firstOrNull { it.id == path[1] }?.still
            ?: throw FileNotFoundException("No such picture")
        return ParcelFileDescriptor.open(Pictures.fileFor(context, still), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String? = when (uri.pathSegments.firstOrNull()) {
        "shelf" -> "vnd.android.cursor.dir/vnd.$AUTHORITY.shelf"
        "image" -> "image/jpeg"
        else -> null
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("Read only")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read only")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read only")

    /** By the Binder uid, which the caller cannot choose. Call on the thread the request arrived on. */
    private fun checkCaller(): Context {
        val context = context ?: throw IllegalStateException("Not ready")
        val uid = Binder.getCallingUid()
        if (uid == Process.myUid()) return context
        val packages = context.packageManager
        if (packages.getPackagesForUid(uid)?.contains(HOME_PACKAGE) == true &&
            packages.checkSignatures(uid, Process.myUid()) == PackageManager.SIGNATURE_MATCH
        ) {
            return context
        }
        throw SecurityException("Watch history is private to Rouge and its home screen")
    }

    /** PlayerHub lives on the main thread. Null if that thread did not answer in time. */
    private fun lists(context: Context): Lists? {
        val read = {
            PlayerHub.load(context)
            Lists.now()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) return read()
        PlayerHub.preload(context) // waits for the disk here, so the main thread doesn't
        val task = FutureTask(read)
        main.post(task)
        return try {
            task.get(TIMEOUT_SEC, TimeUnit.SECONDS)
        } catch (e: Exception) {
            task.cancel(false)
            Log.w(TAG, "Could not read the shelf", e)
            null
        }
    }

    private fun playIntent(context: Context, id: String): String =
        Intent(OpenActivity.ACTION_PLAY)
            .setClass(context, OpenActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(OpenActivity.EXTRA_ID, id)
            .toUri(Intent.URI_INTENT_SCHEME)

    /** Everything the shelf is made of, as it was at one moment. Main thread to make one. */
    class Lists(val saved: List<SavedVideo>, val queue: List<PlayRequest>, val playlists: List<Playlist>, val marks: Map<String, WatchMark>) {
        companion object {
            fun now() = Lists(PlayerHub.saved.value, PlayerHub.queue.value, PlayerHub.playlists.value, PlayerHub.marks.value)
        }
    }

    companion object {
        private const val TAG = "ZbShelf"
        private const val AUTHORITY = "com.zerobuffer.cast.tv.home"
        private const val HOME_PACKAGE = "com.gathin.tvhome"
        private const val TIMEOUT_SEC = 4L
        private val COLUMNS = arrayOf("id", "kind", "title", "subtitle", "progress", "image", "intent")
        val SHELF_URI: Uri = Uri.parse("content://$AUTHORITY/shelf")

        fun rows(context: Context, lists: Lists): List<HomeShelf.Row> = HomeShelf.rows(
            lists.saved,
            lists.queue,
            HomeShelf.Labels(
                minutesLeft = { context.getString(R.string.card_minutes_left, it) },
                resume = context.getString(R.string.row_continue),
                upNext = context.getString(R.string.row_up_next),
                untitled = context.getString(R.string.shelf_untitled),
                videos = { context.resources.getQuantityString(R.plurals.shelf_videos, it, it) },
            ),
            lists = lists.playlists,
            mark = lists.marks::get,
            marks = lists.marks.values,
        )
    }
}
