package com.chessblitz

import javax.sound.sampled.AudioSystem
import kotlin.test.Test
import kotlin.test.assertTrue

class ChessSoundEffectsTest {
    @Test
    fun `bundled wooden move sound is a short decodable wav`() {
        val resource = requireNotNull(javaClass.getResource("/audio/wood-move.wav"))

        AudioSystem.getAudioInputStream(resource).use { audio ->
            val seconds = audio.frameLength.toDouble() / audio.format.frameRate

            assertTrue(seconds in 0.1..1.0)
            assertTrue(audio.format.sampleRate >= 22_000)
        }
    }
}
