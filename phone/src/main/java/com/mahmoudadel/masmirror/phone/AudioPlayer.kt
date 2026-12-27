package com.mahmoudadel.masmirror.phone

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import java.nio.ByteBuffer

/** AAC playback from the TV into an AudioTrack. Silent streams simply produce nothing. */
class AudioPlayer {
    private var codec: MediaCodec? = null
    private var track: AudioTrack? = null
    private val info = MediaCodec.BufferInfo()
    private var ptsUs = 0L

    @Volatile
    var active = false
        private set

    fun onCsd(csd: ByteArray) {
        release()
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 2)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(csd))
            val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            decoder.configure(format, null, null, 0)
            decoder.start()
            codec = decoder
            val bufferSize = AudioTrack.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(16384)
            val audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            audioTrack.play()
            track = audioTrack
            active = true
            ptsUs = 0
        } catch (t: Throwable) {
            Log.w(TAG, "audio decoder failed", t)
            release()
        }
    }

    fun onFrame(data: ByteArray) {
        val decoder = codec ?: return
        val index = try { decoder.dequeueInputBuffer(0) } catch (t: Throwable) { -1 }
        if (index >= 0) {
            try {
                val buffer = decoder.getInputBuffer(index) ?: return
                buffer.clear()
                buffer.put(data)
                ptsUs += 21_333
                decoder.queueInputBuffer(index, 0, data.size, ptsUs, 0)
            } catch (_: Throwable) {
                return
            }
        }
        while (true) {
            val outIndex = try { decoder.dequeueOutputBuffer(info, 0) } catch (t: Throwable) { return }
            if (outIndex < 0) return
            val buffer = decoder.getOutputBuffer(outIndex)
            if (buffer != null && info.size > 0) {
                val pcm = ByteArray(info.size)
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                buffer.get(pcm)
                try { track?.write(pcm, 0, pcm.size) } catch (_: Throwable) {}
            }
            try { decoder.releaseOutputBuffer(outIndex, false) } catch (_: Throwable) {}
        }
    }

    fun release() {
        active = false
        try { track?.stop() } catch (_: Throwable) {}
        try { track?.release() } catch (_: Throwable) {}
        track = null
        try { codec?.stop() } catch (_: Throwable) {}
        try { codec?.release() } catch (_: Throwable) {}
        codec = null
    }

    companion object {
        private const val TAG = "MasMirror/Audio"
        private const val SAMPLE_RATE = 48000
    }
}
