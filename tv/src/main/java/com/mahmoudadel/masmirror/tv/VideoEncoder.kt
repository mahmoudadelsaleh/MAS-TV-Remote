package com.mahmoudadel.masmirror.tv

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Bundle
import android.util.Log
import java.io.ByteArrayOutputStream

/**
 * Screen capture -> hardware H.264 encoder -> frames.
 *
 * One MediaProjection is reused for the whole capture session; changing the quality level
 * only rebuilds the codec and the virtual display, so the phone connection stays up.
 */
class VideoEncoder(
    private val projection: MediaProjection,
    private val densityDpi: Int,
    private val sink: Sink
) {
    interface Sink {
        fun onVideoCsd(csd: ByteArray)
        fun onVideoFrame(data: ByteArray, captureNanos: Long, keyFrame: Boolean)
    }

    @Volatile private var running = false
    private var codec: MediaCodec? = null
    private var display: VirtualDisplay? = null
    private var thread: Thread? = null

    @Volatile
    var level: Quality = Quality.P720
        private set

    @Volatile
    var framesEncoded = 0L
        private set

    @Volatile
    var bytesEncoded = 0L
        private set

    fun start(level: Quality): Boolean {
        this.level = level
        return open(level)
    }

    /** Rebuild the codec at a new level. The caller sends a fresh CSD, which resets the phone decoder. */
    fun changeLevel(newLevel: Quality) {
        if (newLevel == level && codec != null) return
        Log.i(TAG, "changing level ${level.label} -> ${newLevel.label}")
        close()
        level = newLevel
        if (!open(newLevel)) Log.e(TAG, "could not reopen the encoder at ${newLevel.label}")
    }

    fun setBitrate(bps: Int) {
        try {
            codec?.setParameters(Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bps)
            })
        } catch (t: Throwable) {
            Log.w(TAG, "setBitrate failed", t)
        }
    }

    fun requestKeyFrame() {
        try {
            codec?.setParameters(Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            })
        } catch (t: Throwable) {
            Log.w(TAG, "requestKeyFrame failed", t)
        }
    }

    private fun open(q: Quality): Boolean {
        val c = try {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        } catch (t: Throwable) {
            Log.e(TAG, "no H.264 encoder", t)
            return false
        }
        val configured = try {
            c.configure(buildFormat(q, true), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "level ${q.label} rejected with profile/level/CBR, retrying plain", t)
            try {
                c.reset()
                c.configure(buildFormat(q, false), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                true
            } catch (t2: Throwable) {
                Log.e(TAG, "encoder configure failed", t2)
                false
            }
        }
        if (!configured) {
            try { c.release() } catch (_: Throwable) {}
            return false
        }
        val surface = try {
            c.createInputSurface()
        } catch (t: Throwable) {
            Log.e(TAG, "createInputSurface failed", t)
            try { c.release() } catch (_: Throwable) {}
            return false
        }
        try {
            c.start()
        } catch (t: Throwable) {
            Log.e(TAG, "encoder start failed", t)
            try { c.release() } catch (_: Throwable) {}
            return false
        }
        codec = c
        display = try {
            projection.createVirtualDisplay(
                "masmirror",
                q.width, q.height, densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR or DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC,
                surface, null, null
            )
        } catch (t: Throwable) {
            Log.e(TAG, "createVirtualDisplay failed", t)
            try { c.stop(); c.release() } catch (_: Throwable) {}
            codec = null
            return false
        }
        framesEncoded = 0
        bytesEncoded = 0
        running = true
        thread = Thread({ loop(c) }, "video-encoder").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
        Log.i(TAG, "encoder open at ${q.label} ${q.width}x${q.height} ${q.bitrate / 1000}kbps ${q.fps}fps gop=${q.gopSeconds}s")
        return true
    }

    private fun buildFormat(q: Quality, withProfile: Boolean): MediaFormat {
        return MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, q.width, q.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, q.bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, q.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, q.gopSeconds)
            if (withProfile) {
                setInteger(MediaFormat.KEY_PROFILE, q.avcProfile)
                setInteger(MediaFormat.KEY_LEVEL, q.avcLevel)
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }
        }
    }

    private fun loop(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val index = try {
                c.dequeueOutputBuffer(info, 8_000)
            } catch (t: Throwable) {
                if (running) Log.w(TAG, "dequeueOutputBuffer", t)
                break
            }
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val bos = ByteArrayOutputStream()
                    c.outputFormat.getByteBuffer("csd-0")?.let { bos.write(it.copyOut()) }
                    c.outputFormat.getByteBuffer("csd-1")?.let { bos.write(it.copyOut()) }
                    if (bos.size() > 0) sink.onVideoCsd(bos.toByteArray())
                }
                index >= 0 -> {
                    val buf = try { c.getOutputBuffer(index) } catch (t: Throwable) { null }
                    if (buf != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val frame = ByteArray(info.size)
                        buf.get(frame)
                        framesEncoded++
                        bytesEncoded += frame.size.toLong()
                        sink.onVideoFrame(frame, System.nanoTime(), (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0)
                    }
                    try { c.releaseOutputBuffer(index, false) } catch (_: Throwable) {}
                }
            }
        }
    }

    fun stop() {
        close()
    }

    private fun close() {
        running = false
        thread?.let { t ->
            try { t.join(600) } catch (_: Throwable) {}
        }
        thread = null
        try { display?.release() } catch (_: Throwable) {}
        display = null
        codec?.let { c ->
            try { c.stop() } catch (_: Throwable) {}
            try { c.release() } catch (_: Throwable) {}
        }
        codec = null
    }

    companion object {
        private const val TAG = "MasMirrorTv/Video"
    }
}
