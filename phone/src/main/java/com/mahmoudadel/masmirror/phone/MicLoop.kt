package com.mahmoudadel.masmirror.phone

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Log

/**
 * The fallback when the TV refuses playback capture: the phone's own microphone picks up
 * the TV speakers and plays them into the phone. It is a stopgap, not a replacement, and
 * the UI says so.
 */
class MicLoop {
    @Volatile private var running = false
    private var thread: Thread? = null
    private var record: AudioRecord? = null
    private var track: AudioTrack? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running) return true
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(8192)
        val mic = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuffer
            )
        } catch (t: Throwable) {
            Log.w(TAG, "mic refused", t)
            return false
        }
        if (mic.state != AudioRecord.STATE_INITIALIZED) {
            try { mic.release() } catch (_: Throwable) {}
            return false
        }
        val output = try {
            AudioTrack.Builder()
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
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuffer)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (t: Throwable) {
            Log.w(TAG, "track refused", t)
            try { mic.release() } catch (_: Throwable) {}
            return false
        }
        record = mic
        track = output
        try {
            mic.startRecording()
            output.play()
        } catch (t: Throwable) {
            Log.w(TAG, "mic start failed", t)
            stop()
            return false
        }
        running = true
        thread = Thread({ loop(mic, output) }, "phone-mic").apply { isDaemon = true; start() }
        return true
    }

    private fun loop(mic: AudioRecord, output: AudioTrack) {
        val buffer = ByteArray(4096)
        while (running) {
            val read = try { mic.read(buffer, 0, buffer.size) } catch (t: Throwable) { -1 }
            if (read <= 0) continue
            try { output.write(buffer, 0, read) } catch (_: Throwable) {}
        }
    }

    fun stop() {
        running = false
        try { record?.stop() } catch (_: Throwable) {}
        try { track?.stop() } catch (_: Throwable) {}
        thread?.let { try { it.join(300) } catch (_: Throwable) {} }
        thread = null
        try { record?.release() } catch (_: Throwable) {}
        record = null
        try { track?.release() } catch (_: Throwable) {}
        track = null
    }

    companion object {
        private const val TAG = "MasMirror/Mic"
        private const val SAMPLE_RATE = 16000
    }
}
