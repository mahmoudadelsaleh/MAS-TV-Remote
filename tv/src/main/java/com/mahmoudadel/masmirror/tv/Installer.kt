package com.mahmoudadel.masmirror.tv

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.ServerSocket
import java.net.Socket

/** Result of the last install attempt, readable by the phone. */
object InstallState {
    @Volatile var code: Int = Wire.INSTALL_CONFIRM_ON_TV
    @Volatile var message: String = ""
    @Volatile var stage: String = "idle"
    @Volatile var sessionId: Int = -1

    fun toJson(): JSONObject = JSONObject().apply {
        put("code", code)
        put("message", message)
        put("stage", stage)
        put("session", sessionId)
        put("allowed", allowed)
    }

    /** Whether this app may install packages; the phone shows this in plain Arabic. */
    @Volatile var allowed: Boolean = true
}

/**
 * Control port: the phone uploads a new TV APK here and asks for the install result.
 *
 * The APK is installed through PackageInstaller, so the TV shows the normal Android
 * confirmation. The phone can drive that dialog with its D-pad.
 */
/** Single control listener for the process, shared by the capture and update paths. */
object ControlHub {
    private var server: ControlServer? = null

    @Synchronized
    fun ensureStarted(context: Context) {
        if (server != null) return
        val candidate = ControlServer(context.applicationContext, Wire.CONTROL_PORT)
        if (candidate.start()) server = candidate
    }
}

class ControlServer(private val context: Context, private val port: Int) {
    private var server: ServerSocket? = null
    private var thread: Thread? = null

    @Volatile private var running = false

    fun start(): Boolean {
        if (running) return true
        return try {
            val s = ServerSocket(port)
            server = s
            running = true
            thread = Thread({ acceptLoop(s) }, "control-server").apply { isDaemon = true; start() }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "cannot listen on $port", t)
            false
        }
    }

    private fun acceptLoop(s: ServerSocket) {
        while (running) {
            val socket: Socket = try { s.accept() } catch (t: Throwable) { break }
            try { socket.tcpNoDelay = true } catch (_: Throwable) {}
            Thread({ handle(FramedPeer(socket)) }, "control-peer").apply { isDaemon = true; start() }
        }
    }

    private fun handle(peer: FramedPeer) {
        var file: File? = null
        var out: FileOutputStream? = null
        var expected = 0L
        var received = 0L
        try {
            while (!peer.closed) {
                val packet = peer.readPacket() ?: break
                when (packet.type) {
                    Wire.C_APK_BEGIN -> {
                        val json = JSONObject(String(packet.payload, Charsets.UTF_8))
                        expected = json.optLong("size", 0L)
                        val target = File(context.cacheDir, "update-tv.apk")
                        if (target.exists()) target.delete()
                        file = target
                        out = FileOutputStream(target)
                        received = 0
                        InstallState.stage = "uploading"
                        InstallState.code = Wire.INSTALL_CONFIRM_ON_TV
                        InstallState.message = ""
                        peer.sendText(Wire.C_INSTALL_STATUS, InstallState.toJson().toString())
                    }
                    Wire.C_APK_CHUNK -> {
                        val sink = out
                        if (sink != null) {
                            sink.write(packet.payload)
                            received += packet.payload.size
                            if (expected > 0 && received >= expected) {
                                sink.flush()
                                sink.close()
                                out = null
                                InstallState.stage = "installing"
                                peer.sendText(Wire.C_INSTALL_STATUS, InstallState.toJson().toString())
                                startInstall(context, file)
                            }
                        }
                    }
                    Wire.C_INSTALL_STATUS -> peer.sendText(Wire.C_INSTALL_STATUS, InstallState.toJson().toString())
                    Wire.C_STATE_QUERY -> peer.sendText(Wire.C_INSTALL_STATUS, stateJson())
                    Wire.C_OPEN_OVERLAY_SETTINGS -> openSettings(context, "overlay")
                    Wire.C_OPEN_APP_INFO -> openSettings(context, "appinfo")
                    Wire.C_CRASH_LOG -> peer.sendText(Wire.C_CRASH_LOG, CrashLog.read(context) ?: "none")
                    Wire.C_MJPEG_START -> {
                        // Without pairing this is the only way in: ask the TV to raise the
                        // system capture dialog, then tell the phone where the stream is.
                        val alreadyRunning = MjpegHub.running
                        if (!alreadyRunning) raiseCaptureDialog()
                        peer.sendText(
                            Wire.C_MJPEG_STATUS,
                            MjpegHub.status(context, consent = !alreadyRunning).toString()
                        )
                    }
                    Wire.C_MJPEG_STATUS ->
                        peer.sendText(Wire.C_MJPEG_STATUS, MjpegHub.status(context).toString())
                    Wire.C_MJPEG_STOP -> {
                        MjpegService.stop(context)
                        peer.sendText(Wire.C_MJPEG_STATUS, MjpegHub.status(context).toString())
                    }
                    Wire.C_MJPEG_ROTATE -> {
                        MjpegPin.rotate(context)
                        peer.sendText(Wire.C_MJPEG_STATUS, MjpegHub.status(context).toString())
                    }
                    Wire.C_OPEN_INSTALL_SETTINGS -> {
                        openSettings(context, "install")
                        peer.sendText(Wire.C_INSTALL_STATUS, InstallState.toJson().toString())
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "control connection failed", t)
        } finally {
            try { out?.close() } catch (_: Throwable) {}
            peer.close()
        }
    }

    private fun raiseCaptureDialog() {
        try {
            val intent = Intent(context, TvActivity::class.java)
                .setData(Uri.parse("masmirror://mjpeg"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            context.startActivity(intent)
        } catch (t: Throwable) {
            // Android blocks background activity starts unless the app may draw over others.
            Log.w(TAG, "cannot raise the capture dialog from the background", t)
            MjpegHub.lastError = "التلفزيون مش قادر يعرض نافذة التصوير من غير إذن الرسم فوق التطبيقات"
        }
    }

    private fun stateJson(): String {
        val s = CaptureService.state
        return JSONObject().apply {
            put("running", s.running)
            put("peer", s.peerConnected)
            put("level", s.level)
            put("audio", s.audio)
            put("note", s.note)
            put("install", InstallState.toJson())
            put("mjpeg", MjpegHub.running)
        }.toString()
    }

    fun stop() {
        running = false
        try { server?.close() } catch (_: Throwable) {}
        server = null
        thread?.interrupt()
        thread = null
    }

    companion object {
        private const val TAG = "MasMirrorTv/Control"

        fun openSettings(context: Context, screen: String) {
            val intent = when (screen) {
                "overlay" -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                "install" -> Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                else -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
            } catch (t: Throwable) {
                Log.w(TAG, "cannot open $screen settings from the background", t)
            }
        }

        fun startInstall(context: Context, file: File?) {
            if (file == null || !file.exists()) {
                InstallState.code = Wire.INSTALL_FAILED
                InstallState.message = "الملف مش موجود على التلفزيون"
                InstallState.stage = "failed"
                return
            }
            val pm = context.packageManager
            val mayInstall = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || pm.canRequestPackageInstalls()
            InstallState.allowed = mayInstall
            if (!mayInstall) {
                InstallState.code = Wire.INSTALL_NEEDS_PERMISSION
                InstallState.message = "لازم تسمح للتطبيق بالتثبيت من الإعدادات"
                InstallState.stage = "needs_permission"
                return
            }
            try {
                val installer = pm.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(context.packageName)
                }
                val sessionId = installer.createSession(params)
                InstallState.sessionId = sessionId
                installer.openSession(sessionId).use { session ->
                    session.openWrite("base.apk", 0, file.length()).use { writeTo ->
                        file.inputStream().use { input -> input.copyTo(writeTo) }
                        session.fsync(writeTo)
                    }
                    val resultIntent = Intent(context, InstallResultReceiver::class.java)
                        .putExtra(EXTRA_SESSION, sessionId)
                    val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_MUTABLE
                    val pending = android.app.PendingIntent.getBroadcast(context, sessionId, resultIntent, flags)
                    session.commit(pending.intentSender)
                }
                InstallState.code = Wire.INSTALL_CONFIRM_ON_TV
                InstallState.message = "أكد التثبيت على شاشة التلفزيون"
                InstallState.stage = "confirm_on_tv"
                Log.i(TAG, "install session $sessionId committed")
            } catch (t: Throwable) {
                Log.e(TAG, "install failed", t)
                InstallState.code = Wire.INSTALL_FAILED
                InstallState.message = t.message ?: t.javaClass.simpleName
                InstallState.stage = "failed"
            }
        }

        const val EXTRA_SESSION = "session"
    }
}
