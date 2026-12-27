package com.mahmoudadel.masmirror.phone

import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer

/**
 * H.264 decoder straight into the SurfaceView. A frame that arrives when the decoder has
 * no free input buffer is counted as dropped instead of queued, so latency stays flat.
 */
class VideoDecoder {
    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var csd: ByteArray? = null
    private var ptsUs = 0L
    private val info = MediaCodec.BufferInfo()

    @Volatile
    var dropped = 0L
        private set

    @Volatile
    var decodedWidth = 0
        private set

    @Volatile
    var decodedHeight = 0
        private set

    var onSize: ((Int, Int) -> Unit)? = null

    fun setSurface(newSurface: Surface?) {
        if (surface === newSurface) return
        surface = newSurface
        releaseCodec()
        if (newSurface != null) csd?.let { configure(it) }
    }

    fun onCsd(data: ByteArray) {
        csd = data
        if (surface != null) configure(data)
    }

    fun onFrame(data: ByteArray) {
        val decoder = codec ?: return
        val index = try {
            decoder.dequeueInputBuffer(0)
        } catch (t: Throwable) {
            -1
        }
        if (index < 0) {
            dropped++
            return
        }
        try {
            val buffer = decoder.getInputBuffer(index) ?: return
            buffer.clear()
            buffer.put(data)
            ptsUs += 33_333
            decoder.queueInputBuffer(index, 0, data.size, ptsUs, 0)
        } catch (t: Throwable) {
            Log.w(TAG, "queue failed", t)
            return
        }
        drain(decoder)
    }

    private fun drain(decoder: MediaCodec) {
        while (true) {
            val index = try {
                decoder.dequeueOutputBuffer(info, 0)
            } catch (t: Throwable) {
                return
            }
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val format = decoder.outputFormat
                    val width = if (format.containsKey(MediaFormat.KEY_WIDTH)) format.getInteger(MediaFormat.KEY_WIDTH) else 0
                    val height = if (format.containsKey(MediaFormat.KEY_HEIGHT)) format.getInteger(MediaFormat.KEY_HEIGHT) else 0
                    if (width > 0 && height > 0) {
                        decodedWidth = width
                        decodedHeight = height
                        onSize?.invoke(width, height)
                    }
                }
                index >= 0 -> {
                    try { decoder.releaseOutputBuffer(index, true) } catch (_: Throwable) {}
                }
                else -> return
            }
        }
    }

    private fun configure(data: ByteArray) {
        releaseCodec()
        val target = surface ?: return
        val units = splitNals(data)
        if (units.isEmpty()) return
        val width = if (decodedWidth > 0) decodedWidth else 1920
        val height = if (decodedHeight > 0) decodedHeight else 1080
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(units[0]))
            if (units.size > 1) format.setByteBuffer("csd-1", ByteBuffer.wrap(units[1]))
            val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            decoder.configure(format, target, null, 0)
            decoder.start()
            codec = decoder
            ptsUs = 0
        } catch (t: Throwable) {
            Log.e(TAG, "decoder configure failed", t)
        }
    }

    private fun splitNals(data: ByteArray): List<ByteArray> {
        val starts = ArrayList<Int>()
        var i = 0
        while (i + 3 < data.size) {
            if (data[i] == 0.toByte() && data[i + 1] == 0.toByte()) {
                if (data[i + 2] == 1.toByte()) {
                    starts.add(i)
                    i += 3
                    continue
                }
                if (i + 3 < data.size && data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()) {
                    starts.add(i)
                    i += 4
                    continue
                }
            }
            i++
        }
        if (starts.isEmpty()) return listOf(data)
        val units = ArrayList<ByteArray>()
        for (index in starts.indices) {
            val from = starts[index]
            val to = if (index + 1 < starts.size) starts[index + 1] else data.size
            units.add(data.copyOfRange(from, to))
        }
        return units
    }

    fun releaseCodec() {
        val decoder = codec ?: return
        codec = null
        try { decoder.stop() } catch (_: Throwable) {}
        try { decoder.release() } catch (_: Throwable) {}
    }

    fun release() {
        releaseCodec()
        surface = null
        csd = null
    }

    companion object {
        private const val TAG = "MasMirror/Decoder"
    }
}
