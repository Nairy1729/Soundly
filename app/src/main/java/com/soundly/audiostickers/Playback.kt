package com.soundly.audiostickers

import android.content.Context
import android.net.Uri
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

data class Playing(val id: String = "", val active: Boolean = false)
class Playback(private val context: Context) {
    val state = MutableStateFlow(Playing())
    val position = MutableStateFlow(0L)
    private var player: ExoPlayer? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var failure: (() -> Unit)? = null
    init {
        scope.launch {
            while (isActive) {
                player?.let {
                    val current = state.value
                    if (current.id.isNotEmpty() && current.active != it.isPlaying) {
                        state.value = current.copy(active = it.isPlaying)
                    }
                    position.value = it.currentPosition
                }
                delay(90)
            }
        }
    }
    fun toggle(id: String, file: File, start: Long = 0, end: Long? = null): Boolean {
        val same = state.value.id == id
        val activePlayer = player ?: ExoPlayer.Builder(context).build().also {
            it.setAudioAttributes(AudioAttributes.DEFAULT, true)
            it.setHandleAudioBecomingNoisy(true)
            it.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) { release(); failure?.invoke() }
            })
            player = it
        }
        if (same && activePlayer.playWhenReady && activePlayer.playbackState != Player.STATE_ENDED) {
            activePlayer.pause()
            state.value = state.value.copy(active = false)
            return false
        }
        if (!same) {
            val item = MediaItem.Builder().setUri(Uri.fromFile(file))
            if (start > 0 || end != null) {
                val clipping = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(start)
                if (end != null) clipping.setEndPositionMs(end)
                item.setClippingConfiguration(clipping.build())
            }
            activePlayer.setMediaItem(item.build())
            state.value = Playing(id)
            position.value = 0L
            activePlayer.prepare()
        } else if (activePlayer.playbackState == Player.STATE_ENDED) activePlayer.seekTo(0)
        activePlayer.play()
        state.value = Playing(id, true)
        return true
    }
    fun seek(id: String, position: Long) {
        if (state.value.id == id) {
            player?.seekTo(position)
            this.position.value = position
        }
    }
    fun pause() { player?.pause() }
    fun release() { player?.release(); player = null; state.value = Playing(); position.value = 0L }
}

