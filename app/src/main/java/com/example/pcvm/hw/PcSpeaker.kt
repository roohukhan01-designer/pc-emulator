package com.example.pcvm.hw

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.concurrent.thread

/**
 * Real-time PC Speaker synthesizer driven by emulated PIT Channel 2 (port 0x42)
 * and PPI port 0x61 gate bits. Generates authentic 8-bit square-wave tones.
 */
class PcSpeaker {
    @Volatile
    var enabled: Boolean = true

    @Volatile
    private var speakerGate: Boolean = false

    @Volatile
    private var frequencyHz: Double = 0.0

    @Volatile
    private var running: Boolean = false

    private var audioThread: Thread? = null
    private var phase: Double = 0.0

    fun setGate(port61Value: Int) {
        speakerGate = (port61Value and 0x03) == 0x03
    }

    fun setPitDivisor(divisor: Int) {
        val d = if (divisor <= 0) 65536 else divisor
        val hz = 1193182.0 / d.toDouble()
        frequencyHz = hz.coerceIn(20.0, 14000.0)
    }

    fun start() {
        if (running) return
        running = true
        audioThread = thread(start = true, isDaemon = true, name = "PocketPC-Speaker") {
            val sampleRate = 22050
            val chunkSamples = 512
            val buffer = ShortArray(chunkSamples)
            val track = try {
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                if (minBuf <= 0) null else {
                    AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_GAME)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sampleRate)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build()
                        )
                        .setBufferSizeInBytes(maxOf(minBuf, chunkSamples * 4))
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build()
                }
            } catch (_: Throwable) {
                null
            }

            if (track == null) {
                // Headless/Robolectric environment without AudioTrack
                while (running) {
                    Thread.sleep(50)
                }
                return@thread
            }

            try {
                track.play()
                while (running) {
                    val active = enabled && speakerGate && frequencyHz in 30.0..12000.0
                    if (active) {
                        val step = frequencyHz / sampleRate
                        for (i in 0 until chunkSamples) {
                            buffer[i] = if (phase < 0.5) 2600 else -2600
                            phase += step
                            if (phase >= 1.0) phase -= 1.0
                        }
                        track.write(buffer, 0, chunkSamples)
                    } else {
                        buffer.fill(0)
                        track.write(buffer, 0, chunkSamples)
                        Thread.sleep(15)
                    }
                }
            } catch (_: Throwable) {
                // Ignore audio shutdown races
            } finally {
                try {
                    track.stop()
                    track.release()
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun stop() {
        running = false
        speakerGate = false
        audioThread?.interrupt()
        audioThread = null
    }
}
