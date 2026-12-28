package org.ccncemu.android.vm

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import org.ccncemu.core.AudioSink

/**
 * Plays the guest's sound. Data arrives on the connection that also carries the picture, so this
 * must never wait: what does not fit is dropped, and a guest that is too slow leaves gaps.
 */
class SpeakerSink : AudioSink {
    private var track: AudioTrack? = null
    private var buffered = 0
    private var startAt = 0

    @Synchronized
    override fun begin(sampleRate: Int, channels: Int) {
        end()
        val mask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val bytesPerSecond = sampleRate * channels * 2
        val minimum = AudioTrack.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        if (minimum <= 0) return
        startAt = maxOf(minimum, bytesPerSecond * PREFILL_MILLIS / 1000)
        buffered = 0
        track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(sampleRate).setChannelMask(mask)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
                )
                .setBufferSizeInBytes(maxOf(startAt * 2, bytesPerSecond * BUFFER_MILLIS / 1000))
                .build()
        }.getOrNull()
    }

    @Synchronized
    override fun write(samples: ByteArray, length: Int) {
        val track = track ?: return
        val written = track.write(samples, 0, length, AudioTrack.WRITE_NON_BLOCKING)
        if (written < 0) return
        buffered += written
        if (track.playState != AudioTrack.PLAYSTATE_PLAYING && buffered >= startAt) track.play()
    }

    @Synchronized
    override fun end() {
        val track = track ?: return
        this.track = null
        if (track.playState != AudioTrack.PLAYSTATE_PLAYING && buffered > 0) track.play()
        // Plays what is left; the track is released afterwards.
        track.stop()
        Thread({
            Thread.sleep(BUFFER_MILLIS.toLong())
            track.release()
        }, "ccnc-sound-end").start()
    }

    private companion object {
        const val PREFILL_MILLIS = 80
        const val BUFFER_MILLIS = 400
    }
}
