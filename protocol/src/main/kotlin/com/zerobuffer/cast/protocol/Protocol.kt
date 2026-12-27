package com.zerobuffer.cast.protocol

import kotlinx.serialization.json.Json

/** Constants shared by the phone sender and the TV receiver. */
object Protocol {
    const val VERSION = 4

    /** First version whose TV app keeps the queue itself. */
    const val VERSION_TV_QUEUE = 3

    /** First version whose TV app keeps playlists, exchanges watch marks and hands out stills. */
    const val VERSION_PLAYLISTS = 4

    /** mDNS / DNS-SD service type the TV app advertises. */
    const val SERVICE_TYPE = "_zbcast._tcp."

    /** Port of the TV receiver's control server. */
    const val TV_PORT = 8765

    /** Port of the phone's media server (local files, Chromecast proxy, subtitles). */
    const val PHONE_PORT = 8766

    const val PATH_PING = "/ping"
    const val PATH_PLAY = "/play"
    const val PATH_CONTROL = "/control"
    const val PATH_QUEUE = "/queue"
    const val PATH_CONTINUE = "/continue"
    const val PATH_EVENTS = "/events"
    const val PATH_PLAYLISTS = "/playlists"
    const val PATH_MARKS = "/marks"
    /** Followed by a still's name, see [HomeShelf.stillName]. */
    const val PATH_STILL = "/still"

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }
}
