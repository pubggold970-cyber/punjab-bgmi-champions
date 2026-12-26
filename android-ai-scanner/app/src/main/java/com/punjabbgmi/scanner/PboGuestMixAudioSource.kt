package com.punjabbgmi.scanner

import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.GetMicrophoneData
import com.pedro.encoder.input.sources.audio.AudioSource
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import java.util.ArrayDeque

/**
 * Mixes host microphone, BGMI playback PCM, and remote guest PCM for PBO RTMP.
 * The microphone is the output clock; auxiliary sources use bounded PCM queues.
 * PCM inputs are signed 16-bit little-endian, 32 kHz, stereo.
 */
class PboGuestMixAudioSource(
    private val microphoneSource: MicrophoneSource = MicrophoneSource()
) : AudioSource(), GetMicrophoneData {

    private val guestLock = Any()
    private val guestQueue = ArrayDeque<ByteArray>()
    private var queuedGuestBytes = 0
    private val gameQueue = ArrayDeque<ByteArray>()
    private var queuedGameBytes = 0
    private var output: GetMicrophoneData? = null
    @Volatile private var guestMuted = false

    override fun create(sampleRate: Int, isStereo: Boolean, echoCanceler: Boolean, noiseSuppressor: Boolean): Boolean {
        require(sampleRate == MIX_SAMPLE_RATE && isStereo) {
            "PBO guest mixer currently requires 32 kHz stereo PCM"
        }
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

    /** Queue resampled BGMI playback PCM from the shared MediaProjection capture. */
    fun setGamePcm16(data: ByteArray, offset: Int = 0, size: Int = data.size): Int {
        if (size <= 0 || offset < 0 || offset + size > data.size) return 0
        val alignedSize = size - (size % BYTES_PER_STEREO_FRAME)
        if (alignedSize <= 0) return 0
        val copy = data.copyOfRange(offset, offset + alignedSize)
        synchronized(guestLock) {
            gameQueue.addLast(copy)
            queuedGameBytes += copy.size
            trimOldest(gameQueue, true)
        }
        return copy.size
    }

    /** Queue resampled remote guest PCM from the non-blocking LiveKit audio callback. */
    fun setGuestPcm16(data: ByteArray, offset: Int = 0, size: Int = data.size): Int {
        if (guestMuted || size <= 0 || offset < 0 || offset + size > data.size) return 0
        val alignedSize = size - (size % BYTES_PER_STEREO_FRAME)
        if (alignedSize <= 0) return 0
        val copy = data.copyOfRange(offset, offset + alignedSize)
        synchronized(guestLock) {
            guestQueue.addLast(copy)
            queuedGuestBytes += copy.size
            trimOldest(guestQueue, false)
        }
        return copy.size
    }

    /**
     * Keep auxiliary audio latency bounded. At 32 kHz stereo, 48 KiB is about
     * 375 ms. If a producer runs ahead, discard its oldest queued audio.
     */
    private fun trimOldest(queue: ArrayDeque<ByteArray>, game: Boolean) {
        while ((if (game) queuedGameBytes else queuedGuestBytes) > MAX_QUEUED_PCM_BYTES &&
            queue.isNotEmpty()
        ) {
            val removed = queue.removeFirst().size
            if (game) queuedGameBytes -= removed else queuedGuestBytes -= removed
        }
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

    private fun takeBytes(queue: ArrayDeque<ByteArray>, size: Int, game: Boolean): ByteArray {
        val result = ByteArray(size) // Missing samples are silence, never stale/repeated audio.
        var written = 0
        synchronized(guestLock) {
            while (written < size && queue.isNotEmpty()) {
                val first = queue.removeFirst()
                val count = minOf(size - written, first.size)
                first.copyInto(result, written, 0, count)
                written += count
                if (game) queuedGameBytes -= count else queuedGuestBytes -= count
                if (count < first.size) queue.addFirst(first.copyOfRange(count, first.size))
            }
        }
        return result
    }

    private fun emitMixedFrame(micFrame: Frame) {
        if (micFrame.size <= 0 || micFrame.offset < 0 ||
            micFrame.offset + micFrame.size > micFrame.buffer.size
        ) return

        val micBytes = micFrame.buffer.copyOfRange(micFrame.offset, micFrame.offset + micFrame.size)
        val guestBytes = if (guestMuted) ByteArray(micFrame.size)
            else takeBytes(guestQueue, micFrame.size, false)
        val gameBytes = takeBytes(gameQueue, micFrame.size, true)
        val mixed = ByteArray(micFrame.size)

        var index = 0
        while (index + 1 < mixed.size) {
            val guestRaw = (guestBytes[index].toInt() and 0xFF) or
                ((guestBytes[index + 1].toInt() and 0xFF) shl 8)
            val micRaw = (micBytes[index].toInt() and 0xFF) or
                ((micBytes[index + 1].toInt() and 0xFF) shl 8)
            val gameRaw = (gameBytes[index].toInt() and 0xFF) or
                ((gameBytes[index + 1].toInt() and 0xFF) shl 8)

            val guestSample = if (guestRaw >= 0x8000) guestRaw - 0x10000 else guestRaw
            val micSample = if (micRaw >= 0x8000) micRaw - 0x10000 else micRaw
            val gameSample = if (gameRaw >= 0x8000) gameRaw - 0x10000 else gameRaw

            // Convex fixed-gain mix (50% mic, 25% game, 25% guest).
            // The weights total 100%, preventing three full-scale inputs from
            // summing past signed 16-bit range and hard-clipping the output.
            val mixedSample = (micSample * MIC_GAIN + gameSample * GAME_GAIN +
                guestSample * GUEST_GAIN) / TOTAL_GAIN
            mixed[index] = (mixedSample and 0xFF).toByte()
            mixed[index + 1] = ((mixedSample shr 8) and 0xFF).toByte()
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
            gameQueue.clear()
            queuedGameBytes = 0
        }
    }

    override fun isRunning(): Boolean = microphoneSource.isRunning()

    override fun release() {
        microphoneSource.release()
    }

    companion object {
        private const val MIX_SAMPLE_RATE = 32000
        private const val BYTES_PER_STEREO_FRAME = 4
        private const val MAX_QUEUED_PCM_BYTES = 48 * 1024
        private const val MIC_GAIN = 50
        private const val GAME_GAIN = 25
        private const val GUEST_GAIN = 25
        private const val TOTAL_GAIN = MIC_GAIN + GAME_GAIN + GUEST_GAIN
    }
}
