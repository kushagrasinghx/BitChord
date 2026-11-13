package com.music.bitchord.playback.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import com.music.bitchord.ui.audio.HemuSplitAudioManager

/**
 * Native Dual Audio Engine providing independent simultaneous playback for Left and Right earbuds.
 * Inspired by Duo Music Player and SplitCloud.
 *
 * Left player is panned strictly to the LEFT channel (Left volume, Right 0).
 * Right player is panned strictly to the RIGHT channel (Left 0, Right volume).
 * Works across all Bluetooth earbuds (Galaxy Buds, AirPods, etc.) and wired 3.5mm/Type-C headsets.
 */
object HemuDualAudioPlayer {
    private var playerLeft: MediaPlayer? = null
    private var playerRight: MediaPlayer? = null

    fun loadAndPlayLeft(context: Context, uri: Uri, title: String, artist: String) {
        runCatching {
            playerLeft?.stop()
            playerLeft?.release()
            playerLeft = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                setDataSource(context, uri)
                prepare()
                isLooping = true
                val vol = HemuSplitAudioManager.state.value.leftDeck.volume
                setVolume(vol, 0.0f)
                start()
            }
            HemuSplitAudioManager.updateLeftSong(
                title = title,
                artist = artist,
                uri = uri.toString(),
                duration = playerLeft?.duration?.toLong() ?: 0L
            )
            HemuSplitAudioManager.setLeftPlaying(true)
        }
    }

    fun loadAndPlayRight(context: Context, uri: Uri, title: String, artist: String) {
        runCatching {
            playerRight?.stop()
            playerRight?.release()
            playerRight = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                setDataSource(context, uri)
                prepare()
                isLooping = true
                val vol = HemuSplitAudioManager.state.value.rightDeck.volume
                setVolume(0.0f, vol)
                start()
            }
            HemuSplitAudioManager.updateRightSong(
                title = title,
                artist = artist,
                uri = uri.toString(),
                duration = playerRight?.duration?.toLong() ?: 0L
            )
            HemuSplitAudioManager.setRightPlaying(true)
        }
    }

    fun toggleLeft() {
        playerLeft?.let { p ->
            if (p.isPlaying) {
                p.pause()
                HemuSplitAudioManager.setLeftPlaying(false)
            } else {
                p.start()
                HemuSplitAudioManager.setLeftPlaying(true)
            }
        } ?: HemuSplitAudioManager.toggleLeftPlaying()
    }

    fun toggleRight() {
        playerRight?.let { p ->
            if (p.isPlaying) {
                p.pause()
                HemuSplitAudioManager.setRightPlaying(false)
            } else {
                p.start()
                HemuSplitAudioManager.setRightPlaying(true)
            }
        } ?: HemuSplitAudioManager.toggleRightPlaying()
    }

    fun setLeftVolume(vol: Float) {
        HemuSplitAudioManager.setLeftVolume(vol)
        val state = HemuSplitAudioManager.state.value
        val isMuted = state.leftDeck.isMuted
        val effectiveVol = if (isMuted) 0f else vol
        val swapped = state.swapped
        if (swapped) {
            playerLeft?.setVolume(0f, effectiveVol)
        } else {
            playerLeft?.setVolume(effectiveVol, 0f)
        }
    }

    fun setRightVolume(vol: Float) {
        HemuSplitAudioManager.setRightVolume(vol)
        val state = HemuSplitAudioManager.state.value
        val isMuted = state.rightDeck.isMuted
        val effectiveVol = if (isMuted) 0f else vol
        val swapped = state.swapped
        if (swapped) {
            playerRight?.setVolume(effectiveVol, 0f)
        } else {
            playerRight?.setVolume(0f, effectiveVol)
        }
    }

    fun releaseAll() {
        runCatching {
            playerLeft?.stop()
            playerLeft?.release()
            playerLeft = null
            playerRight?.stop()
            playerRight?.release()
            playerRight = null
        }
    }
}
