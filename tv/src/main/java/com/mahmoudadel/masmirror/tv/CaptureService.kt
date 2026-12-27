package com.mahmoudadel.masmirror.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingQueue

/**
 * Foreground service that owns the capture session: MediaProjection, the H.264 encoder,
 * the optional audio capture and the TCP video server.
 *
 * The service only runs while the phone is driving it. When the phone disconnects the
 * encoder stops and the service shuts down, which also drops the projection.
 */
class CaptureService : Service(), VideoServer.Listener, VideoEncoder.Sink, AudioCapture.Sink {

    private var projection: MediaProjection? = null
    private var server: VideoServer? = null
    private var encoder: VideoEncoder? = null
    private var audio: AudioCapture? = null
    private var peer: FramedPeer? = null
    private var senderThread: Thread? = null
    private var readerThread: Thread? = null
    private var statsThread: Thread? = null
    private var flash: FlashOverlay? = null

    private val frames = LinkedBlockingQueue<Frame>(QUEUE_CAPACITY)
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var audioWanted = true
    @Volatile private var autoQuality = true
    @Volatile private var level = Quality.P720
    @Volatile private var running = false
    @Volatile private var droppedFrames = 0L
    @Volatile private var sentFrames = 0L
    @Volatile private var sentBytes = 0L
    @Volatile private var audioActive = false
    @Volatile private var lastChangeAt = 0L
    @Volatile private var healthyWindows = 0

    private class Frame(val type: Int, val data: ByteArray, val tsNanos: Long)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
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
                    android.util.Log.e("MasMirrorTv/Service", "capture start failed", t)
                    publish(note = "تعذر بدء التصوير: ${t.javaClass.simpleName}")
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val notification = buildNotification(getString(R.string.notif_running))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun startSession(resultCode: Int, data: Intent) {
        if (running) return
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val p = try {
            mpm.getMediaProjection(resultCode, data)
        } catch (t: Throwable) {
            Log.e(TAG, "getMediaProjection failed", t)
            null
        }
        if (p == null) {
            publish(note = "تعذر بدء التصوير: لازم توافق على نافذة التصوير")
            stopSelf()
            return
        }
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                Log.i(TAG, "projection stopped by the system")
                main.post { shutdown("تم إيقاف التصوير من النظام") }
            }
        }, main)
        projection = p
        running = true
        val s = VideoServer(Wire.VIDEO_PORT, this)
        if (!s.start()) {
            publish(note = "تعذر فتح المنفذ ${Wire.VIDEO_PORT} على التلفزيون")
            shutdown("port busy")
            return
        }
        server = s
        ControlHub.ensureStarted(this)
        Discovery.register(this, Wire.CONTROL_PORT)
        flash = FlashOverlay(this).also { it.start() }
        publish(note = "جاهز، افتح تطبيق الموبايل")
        startStatsLoop()
    }

    // region video server callbacks

    override fun onPeerConnected(peer: FramedPeer) {
        this.peer = peer
        droppedFrames = 0
        healthyWindows = 0
        frames.clear()
        startSender(peer)
        startReader(peer)
        startEncoder()
        publish(peerConnected = true, peerAddress = peer.remoteAddress, note = "متصل")
    }

    override fun onPeerDisconnected(peer: FramedPeer) {
        Log.i(TAG, "phone disconnected")
        stopEncoder()
        stopSender()
        this.peer = null
        publish(peerConnected = false, note = "انقطع الاتصال، في انتظار الموبايل")
        main.post { shutdown("انتهت الجلسة") }
    }

    private fun startEncoder() {
        val p = projection ?: return
        val dpi = resources.displayMetrics.densityDpi
        val e = VideoEncoder(p, dpi, this)
        if (!e.start(level)) {
            publish(note = "التلفزيون مش قادر يشفر H.264")
            return
        }
        encoder = e
        if (audioWanted) {
            val a = AudioCapture(p, this)
            audioActive = a.start()
            audio = if (audioActive) a else null
        }
        publish(audio = audioActive)
    }

    private fun stopEncoder() {
        encoder?.stop()
        encoder = null
        audio?.stop()
        audio = null
        audioActive = false
    }

    override fun onVideoCsd(csd: ByteArray) {
        frames.offer(Frame(Wire.T_VIDEO_CSD, csd, 0L)) || dropOldest(Frame(Wire.T_VIDEO_CSD, csd, 0L))
    }

    override fun onVideoFrame(data: ByteArray, captureNanos: Long, keyFrame: Boolean) {
        val frame = Frame(Wire.T_VIDEO_FRAME, data, captureNanos)
        if (!frames.offer(frame)) {
            if (keyFrame) {
                frames.clear()
                if (!frames.offer(frame)) droppedFrames++
            } else {
                droppedFrames++
            }
        }
    }

    private fun dropOldest(frame: Frame): Boolean {
        frames.poll()
        return frames.offer(frame)
    }

    override fun onAudioCsd(csd: ByteArray) {
        frames.offer(Frame(Wire.T_AUDIO_CSD, csd, 0L)) || dropOldest(Frame(Wire.T_AUDIO_CSD, csd, 0L))
    }

    override fun onAudioFrame(data: ByteArray) {
        val frame = Frame(Wire.T_AUDIO_FRAME, data, 0L)
        if (!frames.offer(frame)) droppedFrames++
    }

    // endregion

    private fun startSender(peer: FramedPeer) {
        stopSender()
        senderThread = Thread({
            val header = ByteArray(8)
            while (peer === this.peer && !peer.closed) {
                val frame = try {
                    frames.take()
                } catch (t: InterruptedException) {
                    break
                }
                when (frame.type) {
                    Wire.T_VIDEO_FRAME -> {
                        header[0] = (frame.tsNanos ushr 56).toByte()
                        header[1] = (frame.tsNanos ushr 48).toByte()
                        header[2] = (frame.tsNanos ushr 40).toByte()
                        header[3] = (frame.tsNanos ushr 32).toByte()
                        header[4] = (frame.tsNanos ushr 24).toByte()
                        header[5] = (frame.tsNanos ushr 16).toByte()
                        header[6] = (frame.tsNanos ushr 8).toByte()
                        header[7] = frame.tsNanos.toByte()
                        val out = ByteArray(8 + frame.data.size)
                        System.arraycopy(header, 0, out, 0, 8)
                        System.arraycopy(frame.data, 0, out, 8, frame.data.size)
                        peer.send(frame.type, out)
                        sentFrames++
                        sentBytes += out.size.toLong()
                    }
                    else -> peer.send(frame.type, frame.data)
                }
            }
        }, "frame-sender").apply { isDaemon = true; start() }
    }

    private fun stopSender() {
        senderThread?.interrupt()
        senderThread = null
        frames.clear()
    }

    private fun startReader(peer: FramedPeer) {
        readerThread?.interrupt()
        readerThread = Thread({
            while (peer === this.peer && !peer.closed) {
                val packet = peer.readPacket() ?: break
                when (packet.type) {
                    Wire.T_PING -> {
                        val reply = ByteArray(16)
                        System.arraycopy(packet.payload, 0, reply, 0, minOf(8, packet.payload.size))
                        val now = System.nanoTime()
                        for (i in 0 until 8) reply[8 + i] = (now ushr (56 - 8 * i)).toByte()
                        peer.send(Wire.T_PONG, reply)
                    }
                    Wire.T_CMD -> handleCommand(peer, String(packet.payload, Charsets.UTF_8))
                }
            }
            if (peer === this.peer) main.post { onPeerDisconnected(peer) }
        }, "peer-reader").apply { isDaemon = true; start() }
    }

    private fun handleCommand(peer: FramedPeer, json: String) {
        val obj = try { JSONObject(json) } catch (t: Throwable) { return }
        when (obj.optString("cmd")) {
            "quality" -> {
                val q = Quality.byName(obj.optString("level"))
                if (q != null) {
                    autoQuality = false
                    applyLevel(q, force = true)
                }
            }
            "auto" -> {
                autoQuality = obj.optBoolean("on", true)
                if (!autoQuality) {
                    Quality.byLabel(obj.optString("level"))?.let { applyLevel(it, force = false) }
                }
                sendStatus(peer)
            }
            "audio" -> {
                audioWanted = obj.optBoolean("on", true)
                if (audioWanted && audio == null) {
                    val p = projection
                    if (p != null) {
                        val a = AudioCapture(p, this)
                        audioActive = a.start()
                        audio = if (audioActive) a else null
                        publish(audio = audioActive, note = if (audioActive) "الصوت شغال" else "التلفزيون رفض تسجيل الصوت")
                    }
                } else if (!audioWanted) {
                    audio?.stop()
                    audio = null
                    audioActive = false
                    publish(audio = false)
                }
                sendStatus(peer)
            }
            "keyframe" -> encoder?.requestKeyFrame()
            "stop" -> main.post { shutdown("طلب الموبايل") }
        }
    }

    private fun applyLevel(q: Quality, force: Boolean) {
        if (!force && q == level) return
        val changed = q != level
        level = q
        lastChangeAt = System.currentTimeMillis()
        if (changed) {
            encoder?.changeLevel(q)
            encoder?.requestKeyFrame()
            publish(level = q.label)
        }
    }

    private fun startStatsLoop() {
        statsThread?.interrupt()
        statsThread = Thread({
            var lastFrames = 0L
            var lastBytes = 0L
            while (running) {
                try {
                    Thread.sleep(1000)
                } catch (t: InterruptedException) {
                    break
                }
                val f = sentFrames
                val b = sentBytes
                val fps = (f - lastFrames).toDouble()
                val kbps = ((b - lastBytes) * 8 / 1000).toInt()
                lastFrames = f
                lastBytes = b
                val q = frames.size
                maybeAdapt(fps, q)
                val p = peer ?: continue
                sendStatus(p, fps = fps, kbps = kbps, queue = q)
            }
        }, "stats").apply { isDaemon = true; start() }
    }

    /** Auto mode: step down when frames are being dropped, back up after a calm stretch. */
    private fun maybeAdapt(fps: Double, queueDepth: Int) {
        if (!autoQuality) return
        val now = System.currentTimeMillis()
        if (now - lastChangeAt < CHANGE_COOLDOWN_MS) return
        val struggling = droppedFrames > 0 && (queueDepth >= QUEUE_CAPACITY - 1 || fps < level.fps * 0.75)
        if (struggling) {
            healthyWindows = 0
            val lower = Quality.ordered().lastOrNull { it.bitrate < level.bitrate }
            if (lower != null) {
                Log.i(TAG, "auto: stepping down to ${lower.label}")
                droppedFrames = 0
                applyLevel(lower, force = true)
            }
        } else {
            if (queueDepth <= 1 && droppedFrames == 0L) healthyWindows++ else healthyWindows = 0
            if (healthyWindows >= 10) {
                healthyWindows = 0
                val higher = Quality.ordered().firstOrNull { it.bitrate > level.bitrate }
                if (higher != null) {
                    Log.i(TAG, "auto: stepping up to ${higher.label}")
                    applyLevel(higher, force = true)
                }
            }
        }
    }

    private fun sendStatus(peer: FramedPeer, fps: Double = 0.0, kbps: Int = 0, queue: Int = 0) {
        val json = JSONObject().apply {
            put("res", "${level.width}x${level.height}")
            put("level", level.label)
            put("fps", fps)
            put("kbps", kbps)
            put("queue", queue)
            put("dropped", droppedFrames)
            put("audio", audioActive)
            put("auto", autoQuality)
            put("bitrate", level.bitrate)
        }
        peer.sendText(Wire.T_STAT, json.toString())
    }

    private fun publish(
        peerConnected: Boolean? = null,
        peerAddress: String? = null,
        level: String? = null,
        audio: Boolean? = null,
        note: String? = null
    ) {
        val old = state
        state = old.copy(
            running = running,
            peerConnected = peerConnected ?: old.peerConnected,
            peerAddress = peerAddress ?: old.peerAddress,
            level = level ?: old.level,
            audio = audio ?: old.audio,
            auto = autoQuality,
            note = note ?: old.note
        )
    }

    private fun shutdown(reason: String) {
        if (!running) return
        running = false
        stopEncoder()
        stopSender()
        readerThread?.interrupt()
        readerThread = null
        server?.stop()
        server = null
        Discovery.unregister()
        flash?.stop()
        flash = null
        try { projection?.stop() } catch (_: Throwable) {}
        projection = null
        state = State(running = false, note = reason)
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
        stopEncoder()
        stopSender()
        server?.stop()
        Discovery.unregister()
        flash?.stop()
        flash = null
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(text: String): Notification {
        val intent = Intent(this, TvActivity::class.java)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pi = PendingIntent.getActivity(this, 0, intent, flags)
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    data class State(
        val running: Boolean = false,
        val peerConnected: Boolean = false,
        val peerAddress: String = "",
        val level: String = "720p",
        val auto: Boolean = true,
        val audio: Boolean = false,
        val note: String = ""
    )

    companion object {
        private const val TAG = "MasMirrorTv/Service"
        private const val CHANNEL_ID = "mirror"
        private const val NOTIF_ID = 42
        private const val QUEUE_CAPACITY = 4
        private const val CHANGE_COOLDOWN_MS = 4000L

        const val ACTION_START = "com.mahmoudadel.masmirror.tv.action.START"
        const val ACTION_STOP = "com.mahmoudadel.masmirror.tv.action.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        @Volatile
        var state: State = State()
            private set
    }
}
