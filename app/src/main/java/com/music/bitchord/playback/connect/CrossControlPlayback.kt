package com.music.bitchord.playback.connect

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.music.bitchord.data.connect.ConnectProtocol
import com.music.bitchord.data.connect.ConnectTrack
import com.music.bitchord.data.connect.CrossControlServiceBridge
import com.music.bitchord.data.connect.DesktopConnectController
import com.music.bitchord.data.connect.LocalQueueSnapshot
import com.music.bitchord.data.connect.PcRemotePlaybackState
import com.music.bitchord.data.connect.toAndroidConnectSong
import com.music.bitchord.data.connect.toConnectTrack
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.playback.QueueShuffle
import com.music.bitchord.playback.toMediaItem
import com.music.bitchord.playback.toSong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Notifies [PlaybackService.SessionPlayer] when Cross Control remote state changes. */
interface CrossControlSink {
    fun onRemotePlaybackChanged()
    fun onRemoteRouteChanged()
    fun onRemoteVolumeChanged()
}

/**
 * Coordinates Android's MediaSession / ExoPlayer with [DesktopConnectController] while
 * Nova Desktop is selected as Android's active playback output.
 */
class CrossControlPlayback(
    private val scope: CoroutineScope,
    private val localPlayer: () -> ExoPlayer?,
    private val onApplyRepeatMode: (Int) -> Unit,
) : CrossControlServiceBridge {

    var sink: CrossControlSink? = null

    @Volatile
    var active: Boolean = false
        private set

    /** True while mirroring remote PC state into ExoPlayer so local listeners don't echo back. */
    @Volatile
    var syncingFromRemote: Boolean = false
        private set

    private var requestedPositionMs: Long = 0L
    private var requestedAt: Long = 0L
    private var lastSyncedIds: List<String> = emptyList()
    private var lastSyncedIndex: Int = -1
    private var lastVolume: Float = -1f

    init {
        scope.launch(Dispatchers.Main.immediate) {
            DesktopConnectController.remote.collect { remote ->
                onRemoteState(remote)
            }
        }
        scope.launch(Dispatchers.Main.immediate) {
            DesktopConnectController.remote
                .map { it.active to it.volume }
                .distinctUntilChanged()
                .collect { (isActive, vol) ->
                    if (isActive && vol != lastVolume) {
                        lastVolume = vol
                        sink?.onRemoteVolumeChanged()
                    }
                }
        }
    }

    val playWhenReady: Boolean
        get() = DesktopConnectController.remote.value.let { it.active && (it.isPlaying || it.isLoading) }

    val isPlaying: Boolean
        get() = DesktopConnectController.remote.value.let { it.active && it.isPlaying && !it.isLoading && !it.buffering }

    val playbackState: Int
        get() {
            val r = DesktopConnectController.remote.value
            return when {
                !r.active -> Player.STATE_IDLE
                r.isLoading || r.buffering -> Player.STATE_BUFFERING
                else -> Player.STATE_READY
            }
        }

    val positionMs: Long
        get() {
            val r = DesktopConnectController.remote.value
            if (!r.active) return 0L
            return if (SystemClock.elapsedRealtime() - requestedAt < SEEK_GRACE_MS) {
                requestedPositionMs
            } else {
                r.estimatedPositionMs()
            }
        }

    val durationMs: Long
        get() {
            val dur = DesktopConnectController.remote.value.effectiveDurationMs()
            return if (dur > 0L) dur else C.TIME_UNSET
        }

    val deviceVolume: Int
        get() = (DesktopConnectController.remote.value.volume * 100f).toInt().coerceIn(0, 100)

    fun play() {
        if (!active) return
        DesktopConnectController.play()
        sink?.onRemotePlaybackChanged()
    }

    fun pause() {
        if (!active) return
        DesktopConnectController.pause()
        sink?.onRemotePlaybackChanged()
    }

    fun seekTo(positionMs: Long) {
        if (!active) return
        val target = positionMs.coerceAtLeast(0L)
        requestedPositionMs = target
        requestedAt = SystemClock.elapsedRealtime()
        DesktopConnectController.seek(target)
        sink?.onRemotePlaybackChanged()
    }

    fun next() {
        if (!active) return
        DesktopConnectController.next()
    }

    fun previous() {
        if (!active) return
        DesktopConnectController.previous()
    }

    fun jumpTo(mediaItemIndex: Int, positionMs: Long = 0L) {
        if (!active) return
        val player = localPlayer() ?: return
        if (mediaItemIndex !in 0 until player.mediaItemCount) return
        val item = player.getMediaItemAt(mediaItemIndex)
        DesktopConnectController.jumpTo(
            videoId = item.mediaId,
            index = mediaItemIndex,
            positionMs = positionMs.coerceAtLeast(0L),
            play = true,
        )
    }

    fun setRepeatMode(repeatMode: Int) {
        if (!active) return
        DesktopConnectController.setRepeat(toConnectRepeat(repeatMode))
    }

    fun toggleShuffle() {
        if (!active) return
        val next = !DesktopConnectController.remote.value.shuffle
        DesktopConnectController.setShuffle(next)
    }

    fun setVolume(volume: Float) {
        if (!active) return
        DesktopConnectController.setVolume(volume.coerceIn(0f, 1f))
    }

    /**
     * When the user picks a new song/album/playlist on Android while connected to PC,
     * send that queue straight to the PC instead of playing locally on the phone.
     */
    fun handleLocalSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ): Boolean {
        if (!active || syncingFromRemote) return false
        val songs = mediaItems.map { it.toSong() }
        val playable = songs.withIndex().filter { it.value.localPath == null && it.value.localUri == null }
        val mappedIdx = playable.indexOfFirst { it.index == startIndex }.let {
            if (it >= 0) it else 0
        }
        val tracks = playable.map { it.value.toConnectTrack() }
        if (tracks.isEmpty()) return false
        val windowStart = (mappedIdx - 10).coerceAtLeast(0)
        val windowTracks = tracks.drop(windowStart).take(ConnectProtocol.MAX_QUEUE_ITEMS)
        val windowIndex = (mappedIdx - windowStart).coerceIn(0, windowTracks.lastIndex)
        val player = localPlayer()
        if (player != null) {
            syncingFromRemote = true
            try {
                player.pause()
                player.setMediaItems(mediaItems, startIndex.coerceIn(mediaItems.indices), 0L)
                player.prepare()
            } finally {
                syncingFromRemote = false
            }
        }
        DesktopConnectController.loadQueue(
            tracks = windowTracks,
            index = windowIndex,
            positionMs = startPositionMs.coerceAtLeast(0L),
            play = playWhenReady,
            repeatMode = toConnectRepeat(player?.repeatMode ?: Player.REPEAT_MODE_OFF),
        )
        return true
    }

    fun onLocalQueueEdited() {
        if (!active || syncingFromRemote) return
        val player = localPlayer() ?: return
        val currentIdx = player.currentMediaItemIndex
        if (currentIdx < 0 || currentIdx >= player.mediaItemCount) return
        val upcoming = ((currentIdx + 1) until player.mediaItemCount)
            .map { player.getMediaItemAt(it).toSong() }
            .filter { it.localPath == null && it.localUri == null }
            .take(ConnectProtocol.MAX_QUEUE_ITEMS)
            .map { it.toConnectTrack() }
        DesktopConnectController.updateUpcoming(upcoming)
    }

    fun onLocalStartedPlaying(player: Player) {
        if (!active || syncingFromRemote) return
        player.pause()
        play()
    }

    fun release() {
        active = false
        lastSyncedIds = emptyList()
        lastSyncedIndex = -1
    }

    // ---- CrossControlServiceBridge -----------------------------------------

    override val isLocallyPlayingOrStarting: Boolean
        get() = localPlayer()?.let { it.playWhenReady && it.playbackState != Player.STATE_ENDED } == true

    override fun localQueueSnapshot(): LocalQueueSnapshot? {
        val player = localPlayer() ?: return null
        val count = player.mediaItemCount
        if (count == 0) return null
        val songs = (0 until count).map { player.getMediaItemAt(it).toSong() }
        val currentIdx = player.currentMediaItemIndex.coerceIn(0, songs.lastIndex)
        val current = songs[currentIdx]
        val playable = songs.withIndex().filter { it.value.localPath == null && it.value.localUri == null }
        val playableIdx = playable.indexOfFirst { it.index == currentIdx }
        if (playableIdx < 0) {
            val isLocalOnly = current.localPath != null || current.localUri != null
            return LocalQueueSnapshot(
                tracks = emptyList(),
                index = -1,
                positionMs = 0L,
                playing = false,
                repeatMode = toConnectRepeat(player.repeatMode),
                hasOnlyLocalUnplayableTrack = isLocalOnly,
            )
        }
        val start = (playableIdx - 10).coerceAtLeast(0)
        val tracks = playable.drop(start).take(ConnectProtocol.MAX_QUEUE_ITEMS).map { (_, song) ->
            val dur = if (song.videoId == current.videoId && player.duration > 0L) player.duration else 0L
            song.toConnectTrack(dur)
        }
        return LocalQueueSnapshot(
            tracks = tracks,
            index = (playableIdx - start).coerceIn(0, tracks.lastIndex),
            positionMs = player.currentPosition.coerceAtLeast(0L),
            playing = isLocallyPlayingOrStarting,
            repeatMode = toConnectRepeat(player.repeatMode),
            hasOnlyLocalUnplayableTrack = false,
        )
    }

    override suspend fun pauseLocalAndConfirm(timeoutMs: Long): Boolean =
        withContext(Dispatchers.Main.immediate) {
            val player = localPlayer() ?: return@withContext true
            syncingFromRemote = true
            try {
                player.pause()
            } finally {
                syncingFromRemote = false
            }
            withTimeoutOrNull(timeoutMs) {
                while (player.isPlaying || player.playWhenReady) delay(20L)
                true
            } == true
        }

    override fun resumeOnPhoneFromRemote(
        tracks: List<ConnectTrack>,
        currentTrack: ConnectTrack?,
        positionMs: Long,
        play: Boolean,
        repeatMode: String,
    ) {
        val player = localPlayer() ?: return
        active = false
        lastSyncedIds = emptyList()
        lastSyncedIndex = -1

        val androidRepeat = fromConnectRepeat(repeatMode)
        onApplyRepeatMode(androidRepeat)

        val songs = if (tracks.isNotEmpty()) {
            tracks.map { it.toAndroidConnectSong() }
        } else {
            listOfNotNull(currentTrack?.toAndroidConnectSong())
        }

        syncingFromRemote = true
        try {
            if (songs.isNotEmpty()) {
                val targetId = currentTrack?.videoId
                val targetIdx = targetId?.let { id ->
                    songs.indexOfFirst { it.videoId == id }.takeIf { it >= 0 }
                } ?: 0
                val items = songs.map { it.toMediaItem() }
                player.setMediaItems(items, targetIdx, positionMs.coerceAtLeast(0L))
            } else {
                player.seekTo(positionMs.coerceAtLeast(0L))
            }
            if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) {
                player.prepare()
            }
            if (play) {
                player.play()
            } else {
                player.pause()
            }
        } finally {
            syncingFromRemote = false
        }

        sink?.onRemoteRouteChanged()
        sink?.onRemotePlaybackChanged()
    }

    override fun findDurationInLocalQueue(videoId: String): Long {
        val player = localPlayer() ?: return 0L
        for (i in 0 until player.mediaItemCount) {
            val item = player.getMediaItemAt(i)
            if (item.mediaId == videoId) {
                val dur = item.toSong().durationMillis()
                if (dur > 0L) return dur
            }
        }
        return 0L
    }

    // ---- Remote -> Local mirror --------------------------------------------

    private fun onRemoteState(remote: PcRemotePlaybackState) {
        val wasActive = active
        if (!remote.active) {
            if (wasActive) {
                active = false
                lastSyncedIds = emptyList()
                lastSyncedIndex = -1
                sink?.onRemoteRouteChanged()
                sink?.onRemotePlaybackChanged()
            }
            return
        }

        active = true
        requestedAt = 0L

        val player = localPlayer()
        if (!wasActive) {
            if (player != null && (player.isPlaying || player.playWhenReady)) {
                syncingFromRemote = true
                try {
                    player.pause()
                } finally {
                    syncingFromRemote = false
                }
            }
            sink?.onRemoteRouteChanged()
        }

        if (player != null) {
            mirrorQueueToLocalPlayer(player, remote)
            val androidRepeat = fromConnectRepeat(remote.repeatMode)
            if (player.repeatMode != androidRepeat) {
                syncingFromRemote = true
                try {
                    onApplyRepeatMode(androidRepeat)
                } finally {
                    syncingFromRemote = false
                }
            }
        }
        if (QueueShuffle.enabled.value != remote.shuffle) {
            QueueShuffle.setEnabled(remote.shuffle)
        }

        sink?.onRemotePlaybackChanged()
    }

    private fun mirrorQueueToLocalPlayer(player: ExoPlayer, remote: PcRemotePlaybackState) {
        val queueTracks = if (remote.queue.isNotEmpty()) {
            remote.queue
        } else {
            listOfNotNull(remote.track)
        }
        if (queueTracks.isEmpty()) return

        val desiredIds = queueTracks.map { it.videoId }
        val desiredIndex = when {
            remote.queueIndex in queueTracks.indices -> remote.queueIndex
            remote.track != null -> queueTracks.indexOfFirst { it.videoId == remote.track.videoId }.coerceAtLeast(0)
            else -> 0
        }

        val currentIds = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        if (currentIds != desiredIds) {
            syncingFromRemote = true
            try {
                val items = queueTracks.map { it.toAndroidConnectSong().toMediaItem() }
                player.pause()
                player.setMediaItems(items, desiredIndex, 0L)
                lastSyncedIds = desiredIds
                lastSyncedIndex = desiredIndex
            } finally {
                syncingFromRemote = false
            }
        } else if (player.currentMediaItemIndex != desiredIndex && desiredIndex in 0 until player.mediaItemCount) {
            syncingFromRemote = true
            try {
                player.seekTo(desiredIndex, 0L)
                lastSyncedIndex = desiredIndex
            } finally {
                syncingFromRemote = false
            }
        }
    }

    companion object {
        private const val SEEK_GRACE_MS = 1_500L

        fun toConnectRepeat(repeatMode: Int): String = when (repeatMode) {
            Player.REPEAT_MODE_ONE -> ConnectProtocol.REPEAT_ONE
            Player.REPEAT_MODE_ALL -> ConnectProtocol.REPEAT_ALL
            else -> ConnectProtocol.REPEAT_OFF
        }

        fun fromConnectRepeat(repeatMode: String): Int = when (repeatMode.uppercase()) {
            ConnectProtocol.REPEAT_ONE -> Player.REPEAT_MODE_ONE
            ConnectProtocol.REPEAT_ALL -> Player.REPEAT_MODE_ALL
            else -> Player.REPEAT_MODE_OFF
        }
    }
}
