package com.zerobuffer.cast.tv

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.zerobuffer.cast.protocol.HomeShelf
import kotlinx.coroutines.launch

/** Tells the home screen app when the shelf it shows is out of date, and tidies the stills. */
object ShelfChanges {
    private const val DEBOUNCE_MS = 750L

    private val main = Handler(Looper.getMainLooper())
    private var context: Context? = null
    private var pendingStop = false

    // What the home screen was last told about. Only touched on Stills.io.
    private var shortSignature = emptyList<String>()
    private var fullSignature = emptyList<String>()

    /** Main thread, once, when the lists have been read from disk. */
    fun start(context: Context) {
        val app = context.applicationContext
        this.context = app
        val lists = HomeShelfProvider.Lists.now()
        Stills.io.launch {
            val rows = HomeShelfProvider.rows(app, lists)
            shortSignature = HomeShelf.signature(rows, false) { Pictures.fileFor(app, it).lastModified() }
            fullSignature = HomeShelf.signature(rows, true) { Pictures.fileFor(app, it).lastModified() }
        }
    }

    /** Main thread. [stopped] also reports how far playback got, not just which videos are listed. */
    fun schedule(stopped: Boolean = false) {
        pendingStop = pendingStop || stopped
        main.removeCallbacks(check)
        main.postDelayed(check, DEBOUNCE_MS)
    }

    private val check = Runnable {
        val app = context ?: return@Runnable
        val stopped = pendingStop
        pendingStop = false
        val lists = HomeShelfProvider.Lists.now()
        val playing = PlayerHub.currentRequest
        Stills.io.launch {
            val stamp = { name: String -> Pictures.fileFor(app, name).lastModified() }
            val rows = HomeShelfProvider.rows(app, lists)
            val short = HomeShelf.signature(rows, false, stamp)
            val full = HomeShelf.signature(rows, true, stamp)
            if (short != shortSignature || (stopped && full != fullSignature)) {
                shortSignature = short
                fullSignature = full
                app.contentResolver.notifyChange(HomeShelfProvider.SHELF_URI, null)
            }
            val wanted = lists.saved.map { it.request } + lists.queue + lists.playlists.flatMap { it.items } + listOfNotNull(playing)
            // What the home screen would show without a picture, if there is one to be had.
            val bare = rows.mapNotNullTo(HashSet()) { row -> row.still?.takeIf { stamp(it) == 0L } }
            wanted.filter { it.art != null && HomeShelf.stillName(it) in bare }.take(4).forEach { Pictures.load(app, it) }
            Stills.prune(app, wanted.mapTo(HashSet(), HomeShelf::stillName))
        }
    }
}
