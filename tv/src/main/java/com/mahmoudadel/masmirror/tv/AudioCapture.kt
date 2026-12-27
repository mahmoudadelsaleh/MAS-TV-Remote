package com.mahmoudadel.masmirror.tv

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.util.Log

/**
 * Captures the TV's playback audio into AAC and hands the frames to the stream.
 *
 * Android only allows playback capture from apps that permit it. Most media apps and every
 * DRM-protected player do not, so a silent stream here is a normal outcome, not a bug: the
 * service reports "no audio" and the phone keeps the video.
 */
class AudioCapture(
    private val projection: MediaProjection,
    private val sink: Sink
) {
    interface Sink {
        fun onAudioCsd(csd: ByteArray)
        fun onAudioFrame(data: ByteArray)
    }

    @Volatile private var running = false
    private var record: AudioRecord? = null
    private var codec: MediaCodec? = null
    private var thread: Thread? = null

    @Volatile
    var framesEncoded = 0L
        private set

    fun start(): Boolean {
        val config = try {
            AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
        } catch (t: Throwable) {
            Log.w(TAG, "playback capture config rejected", t)
            return false
        }
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        val rec = try {
            AudioRecord.Builder()
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf * 2, 16384))
                .setAudioPlaybackCaptureConfig(config)
                .build()
        } catch (t: Throwable) {
            Log.w(TAG, "AudioRecord rejected playback capture", t)
            return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            Log.w(TAG, "AudioRecord not initialized")
            try { rec.release() } catch (_: Throwable) {}
            return false
        }
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val c = try {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        } catch (t: Throwable) {
            Log.w(TAG, "no AAC encoder", t)
            try { rec.release() } catch (_: Throwable) {}
            return false
        }
        try {
            c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            c.start()
        } catch (t: Throwable) {
            Log.w(TAG, "AAC encoder configure failed", t)
            try { c.release() } catch (_: Throwable) {}
            try { rec.release() } catch (_: Throwable) {}
            return false
        }
        record = rec
        codec = c
        try {
            rec.startRecording()
        } catch (t: Throwable) {
            Log.w(TAG, "startRecording failed", t)
            stop()
            return false
        }
        running = true
        thread = Thread({ loop(rec, c) }, "audio-capture").apply { start() }
        Log.i(TAG, "audio capture started")
        return true
    }

    private fun loop(rec: AudioRecord, c: MediaCodec) {
        val pcm = ByteArray(8192)
        var ptsUs = 0L
        val info = MediaCodec.BufferInfo()
        while (running) {
            val read = try {
                rec.read(pcm, 0, pcm.size)
            } catch (t: Throwable) {
                -1
            }
            if (read > 0) {
                var offset = 0
                while (offset < read && running) {
                    val inIndex = try { c.dequeueInputBuffer(10_000) } catch (t: Throwable) { -1 }
                    if (inIndex < 0) break
                    val buf = c.getInputBuffer(inIndex) ?: break
                    val len = minOf(read - offset, buf.remaining())
                    buf.clear()
                    buf.put(pcm, offset, len)
                    c.queueInputBuffer(inIndex, 0, len, ptsUs, 0)
                    ptsUs += (len / 4L) * 1_000_000L / SAMPLE_RATE
                    offset += len
                }
            }
            while (running) {
                val outIndex = try { c.dequeueOutputBuffer(info, 0) } catch (t: Throwable) { -1 }
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    c.outputFormat.getByteBuffer("csd-0")?.let { sink.onAudioCsd(it.copyOut()) }
                } else if (outIndex >= 0) {
                    val buf = c.getOutputBuffer(outIndex)
                    if (buf != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val frame = ByteArray(info.size)
                        buf.get(frame)
                        framesEncoded++
                        sink.onAudioFrame(frame)
                    }
                    try { c.releaseOutputBuffer(outIndex, false) } catch (_: Throwable) {}
                } else {
                    break
                }
            }
        }
    }

    fun stop() {
        running = false
        try { record?.stop() } catch (_: Throwable) {}
        thread?.let { try { it.join(500) } catch (_: Throwable) {} }
        thread = null
        try { record?.release() } catch (_: Throwable) {}
        record = null
        try { codec?.stop() } catch (_: Throwable) {}
        try { codec?.release() } catch (_: Throwable) {}
        codec = null
    }

    companion object {
        private const val TAG = "MasMirrorTv/Audio"
        private const val SAMPLE_RATE = 48000
    }
}
