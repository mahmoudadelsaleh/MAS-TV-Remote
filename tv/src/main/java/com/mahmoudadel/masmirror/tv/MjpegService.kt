package com.mahmoudadel.masmirror.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.Log
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Fast mode capture: MediaProjection -> ImageReader -> JPEG -> MjpegServer.
 *
 * Nothing is drawn on the TV. The frame gate uses the ImageReader timestamp instead of a
 * fixed sleep, so a static screen costs nothing and a moving one never runs faster than
 * the requested frame cap.
 */
class MjpegService : Service() {

    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var server: MjpegServer? = null
    private var audioServer: AudioServer? = null
    private var audio: AudioCapture? = null

    private var bitmap: Bitmap? = null
    private var pixels: ByteArray? = null
    private val jpegOut = ByteArrayOutputStream(256 * 1024)

    @Volatile private var running = false
    @Volatile private var lastEncodedTs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shutdown("اتوقف من الموبايل")
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                @Suppress("DEPRECATION")
                val data: Intent? = intent.getParcelableExtra(EXTRA_RESULT_DATA)
                if (data == null || code == 0) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                try {
                    startForegroundCompat()
                    startSession(code, data)
                } catch (t: Throwable) {
                    Log.e(TAG, "fast mode start failed", t)
                    MjpegHub.lastError = "تعذر بدء الوضع السريع: ${t.javaClass.simpleName}"
                    shutdown("فشل البدء")
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val notification = buildNotification(getString(R.string.notif_mjpeg))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun startSession(resultCode: Int, data: Intent) {
        if (running) return
        val manager = getSystemService(MediaProjectionManager::class.java)
        val captured = try {
            manager.getMediaProjection(resultCode, data)
        } catch (t: Throwable) {
            Log.e(TAG, "getMediaProjection failed", t)
            null
        }
        if (captured == null) {
            MjpegHub.lastError = "التلفزيون رفض التصوير"
            shutdown("لا يوجد تصوير")
            return
        }
        captured.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                Log.i(TAG, "projection stopped by the system")
                Handler(Looper.getMainLooper()).post { shutdown("النظام وقف التصوير") }
            }
        }, Handler(Looper.getMainLooper()))
        projection = captured

        val metrics = resources.displayMetrics
        val targetWidth = 1280
        val targetHeight = ((targetWidth.toLong() * metrics.heightPixels / metrics.widthPixels).toInt() / 2) * 2
        MjpegHub.width = targetWidth
        MjpegHub.height = targetHeight.coerceIn(480, 1280)
        MjpegHub.encodedFrames = 0
        MjpegHub.encodedBytes = 0
        MjpegHub.skippedFrames = 0
        MjpegHub.lastError = ""

        val work = HandlerThread("mjpeg-capture").apply { start() }
        thread = work
        val handler = Handler(work.looper)
        this.handler = handler

        val imageReader = try {
            ImageReader.newInstance(MjpegHub.width, MjpegHub.height, PixelFormat.RGBA_8888, 2)
        } catch (t: Throwable) {
            Log.e(TAG, "cannot create ImageReader", t)
            MjpegHub.lastError = "مش قادر أجهز قارئ الصور: ${t.javaClass.simpleName}"
            shutdown("فشل القارئ")
            return
        }
        reader = imageReader
        imageReader.setOnImageAvailableListener({ source -> onImage(source) }, handler)

        display = try {
            captured.createVirtualDisplay(
                "masmirror-mjpeg",
                MjpegHub.width,
                MjpegHub.height,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.surface,
                null,
                handler
            )
        } catch (t: Throwable) {
            Log.e(TAG, "cannot create VirtualDisplay", t)
            MjpegHub.lastError = "مش قادر أعمل شاشة افتراضية: ${t.javaClass.simpleName}"
            shutdown("فشل الشاشة")
            return
        }

        val http = MjpegServer(this, Wire.MJPEG_PORT)
        if (!http.start()) {
            shutdown("المنفذ مقفول")
            return
        }
        server = http
        startAudio(captured)
        ControlHub.ensureStarted(this)
        running = true
        MjpegHub.running = true
        Log.i(TAG, "fast mode running at ${MjpegHub.width}x${MjpegHub.height} on ${Wire.MJPEG_PORT}")
    }

    /**
     * Sound where Android allows it. Playback capture only reaches apps that permit it:
     * most DRM players do not, so a refusal here is a normal outcome that the phone shows.
     */
    private fun startAudio(captured: MediaProjection) {
        AudioHub.error = ""
        val socketServer = AudioServer(Wire.AUDIO_PORT)
        if (!socketServer.start()) {
            MjpegHub.audioActive = false
            MjpegHub.audioError = AudioHub.error
            return
        }
        audioServer = socketServer
        val capture = AudioCapture(captured, object : AudioCapture.Sink {
            override fun onAudioCsd(csd: ByteArray) {
                AudioHub.publishCsd(csd)
                AudioHub.running = true
                MjpegHub.audioActive = true
                MjpegHub.audioError = ""
            }

            override fun onAudioFrame(data: ByteArray) {
                AudioHub.publishFrame(data, System.nanoTime())
            }
        })
        if (!capture.start()) {
            AudioHub.error = "التلفزيون مش مسموح له يسجل صوت التطبيقات"
            MjpegHub.audioActive = false
            MjpegHub.audioError = AudioHub.error
            return
        }
        audio = capture
        AudioHub.running = true
    }

    private fun stopAudio() {
        audio?.stop()
        audio = null
        audioServer?.stop()
        audioServer = null
        AudioHub.reset()
        MjpegHub.audioActive = false
    }

    private fun onImage(source: ImageReader) {
        val image: Image = try {
            source.acquireLatestImage()
        } catch (t: Throwable) {
            null
        } ?: return
        try {
            if (!running) return
            val minGap = 1_000_000_000L / MjpegHub.maxFps.coerceIn(1, 30)
            if (lastEncodedTs != 0L && image.timestamp - lastEncodedTs < minGap) {
                MjpegHub.skippedFrames++
                return
            }
            lastEncodedTs = image.timestamp
            val jpeg = encode(image) ?: return
            MjpegHub.publish(MjpegHub.Frame(jpeg, image.timestamp))
        } catch (t: Throwable) {
            Log.w(TAG, "frame dropped: ${t.javaClass.simpleName}")
            MjpegHub.lastError = "فريم فشل: ${t.javaClass.simpleName}"
        } finally {
            try { image.close() } catch (_: Throwable) {}
        }
    }

    private fun encode(image: Image): ByteArray? {
        val plane = image.planes[0]
        val width = image.width
        val height = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val buffer = plane.buffer
        val target = bitmap ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap = it }
        if (pixelStride == 4 && rowStride == width * 4) {
            buffer.rewind()
            target.copyPixelsFromBuffer(buffer)
        } else {
            // Rows are padded to the capture buffer stride: copy each row tight.
            val tight = pixels ?: ByteArray(width * height * 4).also { pixels = it }
            val rowBytes = width * 4
            val source = buffer.duplicate()
            for (y in 0 until height) {
                source.position(y * rowStride)
                val room = minOf(rowBytes, source.remaining())
                source.get(tight, y * rowBytes, room)
                if (room < rowBytes) java.util.Arrays.fill(tight, y * rowBytes + room, (y + 1) * rowBytes, 0)
            }
            target.copyPixelsFromBuffer(ByteBuffer.wrap(tight))
        }
        jpegOut.reset()
        if (!target.compress(Bitmap.CompressFormat.JPEG, MjpegHub.quality.coerceIn(20, 90), jpegOut)) return null
        return jpegOut.toByteArray()
    }

    private fun shutdown(reason: String) {
        if (!running && projection == null) {
            stopSelf()
            return
        }
        running = false
        MjpegHub.running = false
        try { display?.release() } catch (_: Throwable) {}
        display = null
        try { reader?.close() } catch (_: Throwable) {}
        reader = null
        server?.stop()
        server = null
        stopAudio()
        try { projection?.stop() } catch (_: Throwable) {}
        projection = null
        handler = null
        thread?.quitSafely()
        thread = null
        bitmap = null
        pixels = null
        Log.i(TAG, "fast mode stopped: $reason")
        stopForegroundCompat()
        stopSelf()
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            stopForeground(true)
        }
    }

    override fun onDestroy() {
        running = false
        MjpegHub.running = false
        try { display?.release() } catch (_: Throwable) {}
        try { reader?.close() } catch (_: Throwable) {}
        server?.stop()
        stopAudio()
        thread?.quitSafely()
        super.onDestroy()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(text: String): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pending = PendingIntent.getActivity(this, 0, Intent(this, TvActivity::class.java), flags)
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentIntent(pending)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "MasMirrorTv/MjpegSvc"
        private const val CHANNEL_ID = "mjpeg"
        private const val NOTIF_ID = 43

        const val ACTION_START = "com.mahmoudadel.masmirror.tv.action.MJPEG_START"
        const val ACTION_STOP = "com.mahmoudadel.masmirror.tv.action.MJPEG_STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, MjpegService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, data)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            try {
                context.startService(Intent(context, MjpegService::class.java).setAction(ACTION_STOP))
            } catch (t: Throwable) {
                Log.w(TAG, "cannot stop fast mode", t)
            }
        }
    }
}
