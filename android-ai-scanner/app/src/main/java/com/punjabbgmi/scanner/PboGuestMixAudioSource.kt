package com.punjabbgmi.scanner

import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.GetMicrophoneData
import com.pedro.encoder.input.sources.audio.AudioSource
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import java.util.ArrayDeque

/**
 * Mixes the phone microphone with remote guest PCM for the PBO RTMP encoder.
 * The phone microphone is the output clock, so host audio continues even when
 * no guest is connected or the guest is temporarily silent.
 *
 * Guest PCM must be signed 16-bit little-endian, 32 kHz, stereo.
 */
class PboGuestMixAudioSource(
    private val microphoneSource: MicrophoneSource = MicrophoneSource()
) : AudioSource(), GetMicrophoneData {

    private val guestLock = Any()
    private val guestQueue = ArrayDeque<ByteArray>()
    private var queuedGuestBytes = 0
    private var output: GetMicrophoneData? = null
    @Volatile private var guestMuted = false

    override fun create(sampleRate: Int, isStereo: Boolean, echoCanceler: Boolean, noiseSuppressor: Boolean): Boolean {
        require(sampleRate == 32000 && isStereo) { "PBO guest mixer currently requires 32 kHz stereo PCM" }
        return microphoneSource.init(sampleRate, isStereo, echoCanceler, noiseSuppressor)
    }

    override fun start(getMicrophoneData: GetMicrophoneData) {
        output = getMicrophoneData
        microphoneSource.start(object : GetMicrophoneData {
            override fun inputPCMData(frame: Frame) {
                emitMixedFrame(frame)
            }
        })
    }

    /** Queue resampled remote guest PCM from the non-blocking LiveKit audio callback. */
    fun setGuestPcm16(data: ByteArray, offset: Int = 0, size: Int = data.size): Int {
        if (guestMuted || size <= 0 || offset < 0 || offset + size > data.size) return 0
        val copy = data.copyOfRange(offset, offset + size)
        synchronized(guestLock) {
            guestQueue.addLast(copy)
            queuedGuestBytes += copy.size
            // Bound latency and memory if the guest sends faster than the encoder consumes.
            while (queuedGuestBytes > 256 * 1024 && guestQueue.isNotEmpty()) {
                queuedGuestBytes -= guestQueue.removeFirst().size
            }
        }
        return copy.size
    }

    fun setGuestMuted(muted: Boolean) {
        guestMuted = muted
        if (muted) synchronized(guestLock) {
            guestQueue.clear()
            queuedGuestBytes = 0
        }
    }

    fun setHostMicrophoneMuted(muted: Boolean) {
        if (muted) microphoneSource.mute() else microphoneSource.unMute()
    }

    fun isHostMicrophoneMuted(): Boolean = microphoneSource.isMuted()

    private fun takeGuestBytes(size: Int): ByteArray {
        val result = ByteArray(size)
        var written = 0
        synchronized(guestLock) {
            while (written < size && guestQueue.isNotEmpty()) {
                val first = guestQueue.removeFirst()
                val count = minOf(size - written, first.size)
                first.copyInto(result, written, 0, count)
                written += count
                queuedGuestBytes -= count
                if (count < first.size) guestQueue.addFirst(first.copyOfRange(count, first.size))
            }
        }
        return result
    }

    private fun emitMixedFrame(micFrame: Frame) {
        if (micFrame.size <= 0 || micFrame.offset < 0 ||
            micFrame.offset + micFrame.size > micFrame.buffer.size) return

        val micBytes = micFrame.buffer.copyOfRange(micFrame.offset, micFrame.offset + micFrame.size)
        val guestBytes = if (guestMuted) ByteArray(micFrame.size) else takeGuestBytes(micFrame.size)
        val mixed = ByteArray(micFrame.size)
        var index = 0
        while (index + 1 < mixed.size) {
            val guestRaw = (guestBytes[index].toInt() and 0xFF) or ((guestBytes[index + 1].toInt() and 0xFF) shl 8)
            val micRaw = (micBytes[index].toInt() and 0xFF) or ((micBytes[index + 1].toInt() and 0xFF) shl 8)
            val guestSample = if (guestRaw >= 0x8000) guestRaw - 0x10000 else guestRaw
            val micSample = if (micRaw >= 0x8000) micRaw - 0x10000 else micRaw
            val sum = (guestSample + micSample).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            mixed[index] = (sum and 0xFF).toByte()
            mixed[index + 1] = ((sum shr 8) and 0xFF).toByte()
            index += 2
        }
        output?.inputPCMData(Frame(mixed, 0, mixed.size, micFrame.timeStamp))
    }

    override fun inputPCMData(frame: Frame) {
        emitMixedFrame(frame)
    }

    override fun stop() {
        output = null
        microphoneSource.stop()
        synchronized(guestLock) {
            guestQueue.clear()
            queuedGuestBytes = 0
        }
    }

    override fun isRunning(): Boolean = microphoneSource.isRunning()

    override fun release() {
        microphoneSource.release()
    }
}
