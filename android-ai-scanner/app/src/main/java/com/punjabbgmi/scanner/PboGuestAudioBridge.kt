package com.punjabbgmi.scanner

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor

/**
 * Bridges decoded LiveKit guest audio into the active RootEncoder mixer.
 * LiveKit callbacks are kept short: copy/convert PCM and enqueue it only.
 */
object PboGuestAudioBridge {
    @Volatile private var activeMixer: PboGuestMixAudioSource? = null
    @Volatile private var guestMuted: Boolean = false

    fun setMuted(muted: Boolean) {
        guestMuted = muted
        activeMixer?.setGuestMuted(muted)
    }

    fun attach(mixer: PboGuestMixAudioSource) {
        activeMixer = mixer
        mixer.setGuestMuted(guestMuted)
    }

    fun detach(mixer: PboGuestMixAudioSource) {
        if (activeMixer === mixer) {
            activeMixer = null
            // Drop queued speech on disconnect so it cannot play after a later reconnect.
            mixer.setGuestMuted(true)
            guestMuted = false
        }
    }

    fun submitPcm16(
        audioData: ByteBuffer,
        bitsPerSample: Int,
        sampleRate: Int,
        channels: Int,
        frames: Int
    ) {
        if (guestMuted) return
        if (bitsPerSample != 16 || sampleRate <= 0 || channels <= 0 || frames <= 0) return
        val input = audioData.duplicate()
        val availableFrames = minOf(frames, input.remaining() / (2 * channels))
        if (availableFrames <= 0) return
        val source = ByteArray(availableFrames * channels * 2)
        input.get(source)
        val outputFrames = (availableFrames.toLong() * 32000L / sampleRate).toInt()
        if (outputFrames <= 0) return
        val output = ByteArray(outputFrames * 4)
        val sourceBuffer = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN)
        val targetBuffer = ByteBuffer.wrap(output).order(ByteOrder.LITTLE_ENDIAN)

        for (frame in 0 until outputFrames) {
            val sourceFrame = minOf(availableFrames - 1, floor(frame * sampleRate.toDouble() / 32000.0).toInt())
            val base = sourceFrame * channels
            val left = sourceBuffer.getShort(base * 2)
            val right = if (channels > 1) sourceBuffer.getShort((base + 1) * 2) else left
            targetBuffer.putShort(frame * 4, left)
            targetBuffer.putShort(frame * 4 + 2, right)
        }
        activeMixer?.setGuestPcm16(output)
    }
}


/** Converts Android playback-capture PCM (48 kHz stereo) to the mixer's 32 kHz stereo clock. */
object PboGameAudioBridge {
    @Volatile private var activeMixer: PboGuestMixAudioSource? = null

    fun attach(mixer: PboGuestMixAudioSource) { activeMixer = mixer }

    fun detach(mixer: PboGuestMixAudioSource) {
        if (activeMixer === mixer) activeMixer = null
    }

    fun submitPcm16(data: ByteArray, sampleRate: Int = 48000, channels: Int = 2) {
        if (sampleRate <= 0 || channels <= 0 || data.size < channels * 2) return
        val input = java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val inputFrames = data.size / (channels * 2)
        val outputFrames = (inputFrames.toLong() * 32000L / sampleRate).toInt()
        if (outputFrames <= 0) return
        val output = ByteArray(outputFrames * 4)
        val target = java.nio.ByteBuffer.wrap(output).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (frame in 0 until outputFrames) {
            val sourceFrame = minOf(inputFrames - 1, (frame.toLong() * sampleRate / 32000L).toInt())
            val base = sourceFrame * channels
            val left = input.getShort(base * channels.coerceAtLeast(1) * 2)
            val right = if (channels > 1) input.getShort((base * channels + 1) * 2) else left
            target.putShort(frame * 4, left)
            target.putShort(frame * 4 + 2, right)
        }
        activeMixer?.setGamePcm16(output)
    }
}
