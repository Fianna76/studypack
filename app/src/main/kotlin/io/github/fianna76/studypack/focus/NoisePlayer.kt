package io.github.fianna76.studypack.focus

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

/**
 * Plays white, pink or brown noise, made on the phone as it plays (no sound files). Fades in and out so it never
 * starts or stops with a click. Pink noise uses Paul Kellet's filter; brown noise is leaky integrated white noise.
 */
class NoisePlayer {

    // Each sound's thread has its own flag, so a new sound can start while the old one fades out.
    private var running: AtomicBoolean? = null
    @Volatile private var target = 0f
    private var playing: FocusSound = FocusSound.SILENCE

    /** Plays [sound] at [volume] (0 to [FocusSettings.MAX_VOLUME]); silence stops it. */
    fun play(sound: FocusSound, volume: Float) {
        target = volume.coerceIn(0f, FocusSettings.MAX_VOLUME)
        if (sound == FocusSound.SILENCE) {
            stop()
            return
        }
        if (running?.get() == true && sound == playing) return
        stop()
        playing = sound
        val flag = AtomicBoolean(true).also { running = it }
        Thread({ loop(sound, flag) }, "focus-noise").apply {
            isDaemon = true
            start()
        }
    }

    /** Fades out and stops (the fade finishes on the sound's own thread, so this never blocks). */
    fun stop() {
        running?.set(false)
        running = null
        playing = FocusSound.SILENCE
    }

    private fun loop(sound: FocusSound, running: AtomicBoolean) {
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val size = maxOf(min, RATE / 5)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(size * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: RuntimeException) {
            running.set(false)
            return
        }
        val random = Random(System.nanoTime())
        val buffer = ShortArray(size / 2)
        var b0 = 0.0; var b1 = 0.0; var b2 = 0.0; var b3 = 0.0; var b4 = 0.0; var b5 = 0.0; var b6 = 0.0
        var brown = 0.0
        var gain = 0f
        val step = 1f / (RATE * FADE_MS / 1000f)
        try {
            track.play()
            while (true) {
                val stopping = !running.get()
                for (i in buffer.indices) {
                    val white = random.nextDouble() * 2 - 1
                    val sample = when (sound) {
                        FocusSound.WHITE -> white * 0.5
                        FocusSound.PINK -> {
                            b0 = 0.99886 * b0 + white * 0.0555179
                            b1 = 0.99332 * b1 + white * 0.0750759
                            b2 = 0.96900 * b2 + white * 0.1538520
                            b3 = 0.86650 * b3 + white * 0.3104856
                            b4 = 0.55000 * b4 + white * 0.5329522
                            b5 = -0.7616 * b5 - white * 0.0168980
                            val pink = b0 + b1 + b2 + b3 + b4 + b5 + b6 + white * 0.5362
                            b6 = white * 0.115926
                            pink * 0.11
                        }
                        FocusSound.BROWN -> {
                            brown = (brown + 0.02 * white) / 1.02
                            brown * 3.5
                        }
                        FocusSound.SILENCE -> 0.0
                    }
                    val goal = if (stopping) 0f else target
                    gain = if (gain < goal) minOf(goal, gain + step) else maxOf(goal, gain - step)
                    buffer[i] = (sample.coerceIn(-1.0, 1.0) * gain * Short.MAX_VALUE).toInt().toShort()
                }
                track.write(buffer, 0, buffer.size)
                if (stopping && gain <= 0f) break
            }
        } catch (_: RuntimeException) {
            // The audio device went away: stop quietly.
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }

    private companion object {
        const val RATE = 22_050
        const val FADE_MS = 1_500L
    }
}
