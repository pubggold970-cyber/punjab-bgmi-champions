package com.punjabbgmi.scanner

import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.GetMicrophoneData
import com.pedro.encoder.input.sources.audio.AudioSource
import com.pedro.encoder.input.sources.audio.BufferAudioSource
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import java.util.ArrayDeque

/**
 * Mixes device microphone PCM with remote guest PCM for the PBO RTMP encoder.
 * Guest PCM must be signed 16-bit little-endian, 32 kHz, stereo.
 * Resample/convert LiveKit audio before calling setGuestPcm16().
 */
class PboGuestMixAudioSource(
    private val microphoneSource: MicrophoneSource = MicrophoneSource(),
    private val guestSource: BufferAudioSource = BufferAudioSource(1000, 100)
) : AudioSource(), GetMicrophoneData {

    private val micLock = Any()
    private val microphoneQueue = ArrayDeque<ByteArray>()
    private var queuedMicrophoneBytes = 0
    private var output: GetMicrophoneData? = null
    @Volatile private var guestMuted = false

    override fun create(sampleRate: Int, isStereo: Boolean, echoCanceler: Boolean, noiseSuppressor: Boolean): Boolean {
        require(sampleRate == 32000 && isStereo) { "PBO guest mixer currently requires 32 kHz stereo PCM" }
        val micReady = microphoneSource.init(sampleRate, isStereo, echoCanceler, noiseSuppressor)
        val guestReady = guestSource.init(sampleRate, isStereo, false, false)
        return micReady && guestReady
    }

    override fun start(getMicrophoneData: GetMicrophoneData) {
        output = getMicrophoneData
        microphoneSource.start(object : GetMicrophoneData {
            override fun inputPCMData(frame: Frame) { enqueueMicrophone(frame) }
        })
        guestSource.start(object : GetMicrophoneData {
            override fun inputPCMData(frame: Frame) { emitMixedFrame(frame) }
        })
    }

    /** Feed resampled remote guest PCM from a non-blocking LiveKit audio callback. */
    fun setGuestPcm16(data: ByteArray, offset: Int = 0, size: Int = data.size): Int {
        if (guestMuted || size <= 0 || offset < 0 || offset + size > data.size) return 0
        return guestSource.setBuffer(data, offset, size)
    }

    fun setGuestMuted(muted: Boolean) { guestMuted = muted }

    fun setHostMicrophoneMuted(muted: Boolean) {
        if (muted) microphoneSource.mute() else microphoneSource.unMute()
    }

    fun isHostMicrophoneMuted(): Boolean = microphoneSource.isMuted()

    private fun enqueueMicrophone(frame: Frame) {
        if (frame.size <= 0 || frame.offset < 0 || frame.offset + frame.size > frame.buffer.size) return
        val copy = frame.buffer.copyOfRange(frame.offset, frame.offset + frame.size)
        synchronized(micLock) {
            microphoneQueue.addLast(copy)
            queuedMicrophoneBytes += copy.size
            while (queuedMicrophoneBytes > 256 * 1024 && microphoneQueue.isNotEmpty()) {
                queuedMicrophoneBytes -= microphoneQueue.removeFirst().size
            }
        }
    }

    private fun takeMicrophoneBytes(size: Int): ByteArray {
        val result = ByteArray(size)
        var written = 0
        synchronized(micLock) {
            while (written < size && microphoneQueue.isNotEmpty()) {
                val first = microphoneQueue.removeFirst()
                val count = minOf(size - written, first.size)
                first.copyInto(result, written, 0, count)
                written += count
                queuedMicrophoneBytes -= count
                if (count < first.size) microphoneQueue.addFirst(first.copyOfRange(count, first.size))
            }
        }
        return result
    }

    private fun emitMixedFrame(guestFrame: Frame) {
        if (guestFrame.size <= 0 || guestFrame.offset < 0 ||
            guestFrame.offset + guestFrame.size > guestFrame.buffer.size) return
        val guestBytes = guestFrame.buffer.copyOfRange(guestFrame.offset, guestFrame.offset + guestFrame.size)
        val micBytes = takeMicrophoneBytes(guestFrame.size)
        val mixed = ByteArray(guestFrame.size)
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
        output?.inputPCMData(Frame(mixed, 0, mixed.size, guestFrame.timeStamp))
    }

    override fun inputPCMData(frame: Frame) { enqueueMicrophone(frame) }

    override fun stop() {
        output = null
        microphoneSource.stop()
        guestSource.stop()
        synchronized(micLock) {
            microphoneQueue.clear()
            queuedMicrophoneBytes = 0
        }
    }

    override fun isRunning(): Boolean = microphoneSource.isRunning() && guestSource.isRunning()

    override fun release() {
        microphoneSource.release()
        guestSource.release()
    }
}