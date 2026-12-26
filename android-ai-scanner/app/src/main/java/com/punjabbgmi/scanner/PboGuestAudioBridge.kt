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
