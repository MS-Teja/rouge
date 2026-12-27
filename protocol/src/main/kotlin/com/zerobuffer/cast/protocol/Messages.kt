package com.zerobuffer.cast.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SubtitleTrack(
    val url: String,
    /** "text/vtt" or "application/x-subrip". */
    val mimeType: String,
    val label: String = "Subtitles",
    val language: String = "und",
    /** HTTP headers needed to fetch the subtitle (same rules as the video). */
    val headers: Map<String, String> = emptyMap(),
)

/** Phone -> TV: start playing this stream. */
@Serializable
data class PlayRequest(
    val title: String,
    val url: String,
    /** Best-known MIME type, e.g. "application/x-mpegURL", "video/mp4", "video/x-matroska". */
    val mimeType: String? = null,
    /** Headers the origin server expects (Referer, Origin, Cookie, User-Agent). */
    val headers: Map<String, String> = emptyMap(),
    val subtitle: SubtitleTrack? = null,
    val startPositionMs: Long = 0L,
    /** The phone's watch-history key, so both sides agree on which video this is. Null = don't remember it. */
    val key: String? = null,
    /** Identifies this one entry of the queue. Unlike [key], two videos from the same page differ (protocol 3). */
    val itemId: String? = null,
    /** Picture for lists: the page's own, or a frame of a video on the phone (protocol 4). */
    val art: String? = null,
    /** The [Playlist] this entry was queued from; null when it was added by hand (protocol 4). */
    val playlistId: String? = null,
    /** Length if known before playing, for "48 min" in lists (protocol 4). */
    val durationMs: Long = 0L,
)

/** Phone -> TV (protocol 4): all playlists, and how far the videos in them were watched. */
@Serializable
data class PlaylistsRequest(
    val playlists: List<Playlist>,
    val marks: List<WatchMark> = emptyList(),
    /** Cleared on the phone, so the TV forgets it too. An older TV app ignores this. */
    val forgotten: Forgotten = Forgotten(),
)

/**
 * Phone -> TV (protocol 3): replaces the TV's "Up next" list. The TV plays it by itself, so the queue keeps
 * going when the phone sleeps or leaves.
 */
@Serializable
data class QueueRequest(
    val items: List<PlayRequest>,
    val autoPlay: Boolean = true,
    /** Set by the phone and echoed in [PlayerStatus.queueRev], so it can tell its own list from an older one. */
    val rev: Long = 0L,
)

@Serializable
enum class ControlAction {
    @SerialName("play") PLAY,
    @SerialName("pause") PAUSE,
    @SerialName("toggle") TOGGLE,
    @SerialName("seek") SEEK,
    @SerialName("seekBy") SEEK_BY,
    @SerialName("stop") STOP,
    @SerialName("subtitles") SUBTITLES,
    @SerialName("volumeUp") VOLUME_UP,
    @SerialName("volumeDown") VOLUME_DOWN,
    /** value = 0..100 (protocol 4). */
    @SerialName("volume") VOLUME,
    /** Skip to the next video in the TV's queue (protocol 3). */
    @SerialName("next") NEXT,
    /** value = [TrackInfo.id]; -1 turns subtitles off, -2 returns video to automatic quality. */
    @SerialName("selectTrack") SELECT_TRACK,
    /** value = speed x 100 (100 = normal). */
    @SerialName("speed") SPEED,
    /** value = subtitle size in percent of default (100 = normal). */
    @SerialName("subtitleSize") SUBTITLE_SIZE,
    /** value = subtitle delay in ms (positive = later). Only for subtitles served by the phone. */
    @SerialName("subtitleDelay") SUBTITLE_DELAY,
    @SerialName("goLive") GO_LIVE,
    /** Show "Up next: <text>" for value seconds on the TV (0 hides it). */
    @SerialName("upNext") UP_NEXT,
}

/**
 * Phone -> TV: remote-control command.
 * [value] meaning: SEEK = absolute ms, SEEK_BY = delta ms (may be negative), SUBTITLES = 1 on / 0 off;
 * see [ControlAction] for the rest.
 */
@Serializable
data class ControlRequest(
    val action: ControlAction,
    val value: Long = 0L,
    val text: String? = null,
)

@Serializable
enum class PlaybackState {
    @SerialName("idle") IDLE,
    @SerialName("buffering") BUFFERING,
    @SerialName("playing") PLAYING,
    @SerialName("paused") PAUSED,
    @SerialName("ended") ENDED,
    @SerialName("error") ERROR,
}

@Serializable
enum class TrackType {
    @SerialName("audio") AUDIO,
    @SerialName("text") TEXT,
    @SerialName("video") VIDEO,
}

/** An audio / subtitle / video track the TV can switch to. */
@Serializable
data class TrackInfo(
    val id: Long,
    val type: TrackType,
    val label: String,
    val language: String? = null,
    val selected: Boolean = false,
)

/** TV -> phone: live player status, pushed over the /events WebSocket. */
@Serializable
data class PlayerStatus(
    val state: PlaybackState = PlaybackState.IDLE,
    val title: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val hasSubtitles: Boolean = false,
    val subtitlesOn: Boolean = false,
    /** 0..100, -1 if unknown. */
    val volumePercent: Int = -1,
    val error: String? = null,
    val isLive: Boolean = false,
    val tracks: List<TrackInfo> = emptyList(),
    val speed: Float = 1f,
    val subtitleSizePercent: Int = 100,
    val subtitleDelayMs: Long = 0L,
    /** e.g. "1080p · H.264 · 24 fps". */
    val videoInfo: String? = null,
    /** The URL being played, so the phone can match status to history entries. */
    val url: String? = null,
    /** Title shown in the TV's "Up next" overlay, if one is showing. */
    val upNext: String? = null,
    /** [PlayRequest.key] of the current video (protocol 3). */
    val key: String? = null,
    /** Seconds until the TV starts the next queued video, or null when no countdown is running (protocol 3). */
    val upNextInSec: Int? = null,
    /** [PlayRequest.itemId] of the current video (protocol 3). */
    val itemId: String? = null,
    /** [QueueRequest.rev] of the TV's queue, and the item ids still waiting in it (protocol 3). */
    val queueRev: Long = 0L,
    val queueIds: List<String> = emptyList(),
)

/** TV -> phone: response to /ping, used to confirm the receiver app is alive. */
@Serializable
data class PingResponse(
    val name: String,
    val protocolVersion: Int = Protocol.VERSION,
)
