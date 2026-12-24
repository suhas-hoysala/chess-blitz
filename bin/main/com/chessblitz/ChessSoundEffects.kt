package com.chessblitz

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import javax.sound.sampled.LineEvent

class ChessSoundEffects(
    private val isEnabled: () -> Boolean,
    private val onError: (String) -> Unit = {},
) : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "chessblitz-sounds").apply { isDaemon = true }
    }
    private val activeClips = ConcurrentHashMap.newKeySet<Clip>()
    private val errorReported = AtomicBoolean(false)
    @Volatile
    private var soundUnavailable = false

    fun move() = play { playResource("/audio/wood-move.wav") }

    fun hint() = play { playTone(740.0, 0.12) }

    fun correct() = play { playChime() }

    private fun play(action: () -> Unit) {
        if (!isEnabled() || soundUnavailable || executor.isShutdown) return
        executor.execute {
            try {
                action()
            } catch (e: Exception) {
                soundUnavailable = true
                if (errorReported.compareAndSet(false, true)) {
                    onError("Chess sounds are unavailable: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun playResource(path: String) {
        val resource = javaClass.getResource(path)
            ?: throw IllegalStateException("Missing sound resource $path")
        val clip = AudioSystem.getClip()
        try {
            AudioSystem.getAudioInputStream(resource).use(clip::open)
            playClip(clip)
        } catch (e: Exception) {
            clip.close()
            throw e
        }
    }

    private fun playChime() {
        val clip = AudioSystem.getClip()
        try {
            val format = AudioFormat(44_100f, 16, 1, true, false)
            val bytes = toneBytes(listOf(660.0, 880.0), 0.32)
            clip.open(format, bytes, 0, bytes.size)
            playClip(clip)
        } catch (e: Exception) {
            clip.close()
            throw e
        }
    }

    private fun playTone(frequency: Double, durationSeconds: Double) {
        val bytes = toneBytes(listOf(frequency), durationSeconds)
        val clip = AudioSystem.getClip()
        try {
            clip.open(AudioFormat(44_100f, 16, 1, true, false), bytes, 0, bytes.size)
            playClip(clip)
        } catch (e: Exception) {
            clip.close()
            throw e
        }
    }

    private fun toneBytes(frequencies: List<Double>, durationSeconds: Double): ByteArray {
        val sampleRate = 44_100
        val sampleCount = (sampleRate * durationSeconds).toInt()
        val bytes = ByteArray(sampleCount * 2)
        for (index in 0 until sampleCount) {
            val segmentLength = sampleCount / frequencies.size
            val segment = minOf(index / segmentLength, frequencies.lastIndex)
            val localIndex = index - segment * segmentLength
            val localLength = if (segment == frequencies.lastIndex) sampleCount - segment * segmentLength else segmentLength
            val progress = localIndex.toDouble() / localLength
            val envelope = minOf(progress * 14, (1 - progress) * 5, 1.0).coerceAtLeast(0.0)
            val sample = (kotlin.math.sin(2 * Math.PI * frequencies[segment] * index / sampleRate) * envelope * Short.MAX_VALUE * 0.13)
                .toInt().toShort()
            bytes[index * 2] = sample.toByte()
            bytes[index * 2 + 1] = (sample.toInt() shr 8).toByte()
        }
        return bytes
    }

    private fun playClip(clip: Clip) {
        activeClips += clip
        clip.addLineListener { event ->
            if (event.type == LineEvent.Type.STOP) {
                activeClips -= clip
                clip.close()
            }
        }
        clip.start()
    }

    override fun close() {
        executor.shutdownNow()
        activeClips.forEach(Clip::close)
        activeClips.clear()
    }
}
