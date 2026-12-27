package com.zerobuffer.cast.tv

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.zerobuffer.cast.protocol.HomeShelf

/**
 * Plays one shelf item for the home screen app, without showing anything of its own. It sits in its own task,
 * so Back in the player returns to wherever the user was.
 */
class OpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        open(intent)
        finish() // Theme.NoDisplay: must happen before onResume
    }

    private fun open(intent: Intent) {
        if (intent.action != ACTION_PLAY) return
        PlayerHub.init(this)
        // Another app can send anything: a malformed extra must not crash us.
        val id = runCatching { intent.getStringExtra(EXTRA_ID) }.getOrNull()
        val target = id?.let { HomeShelf.find(PlayerHub.saved.value, PlayerHub.queue.value, it, PlayerHub.playlists.value) }
        // The same calls HomeActivity's cards make.
        target?.saved?.let { PlayerHub.submit(it.resumed()) }
        target?.queued?.let { PlayerHub.playQueued(it) }
        target?.list?.let { PlayerHub.playPlaylist(it) }
        val screen = if (target == null) HomeActivity::class.java else PlayerActivity::class.java
        startActivity(Intent(this, screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    companion object {
        const val ACTION_PLAY = "com.zerobuffer.cast.tv.action.PLAY"
        const val EXTRA_ID = "id"
    }
}
