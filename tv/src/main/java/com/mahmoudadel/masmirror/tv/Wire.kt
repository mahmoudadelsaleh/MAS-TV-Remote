package com.mahmoudadel.masmirror.tv

import java.nio.ByteBuffer

/**
 * The wire format shared with the phone app. Keep in sync with
 * phone/src/main/java/com/mahmoudadel/masmirror/phone/Wire.kt
 *
 * Every packet is: 1 byte type, 4 byte big-endian payload length, payload.
 */
object Wire {
    const val VIDEO_PORT = 47810
    const val CONTROL_PORT = 47811
    /** Fast mode: MJPEG over plain HTTP, no pairing. Own port so nothing else collides. */
    const val MJPEG_PORT = 47812
    /** Fast mode audio: the AAC stream on its own connection. */
    const val AUDIO_PORT = 47813
    const val SERVICE_TYPE = "_masmirror._tcp."

    // video/audio session (phone -> TV on the same socket: T_PING, T_CMD)
    const val T_VIDEO_CSD = 1
    const val T_VIDEO_FRAME = 2
    const val T_AUDIO_CSD = 3
    const val T_AUDIO_FRAME = 4
    const val T_STAT = 5
    const val T_PING = 6
    const val T_PONG = 7
    const val T_CMD = 8
    const val T_INFO = 9

    // control connection: app update
    const val C_APK_BEGIN = 20
    const val C_APK_CHUNK = 21
    const val C_INSTALL_STATUS = 22
    const val C_OPEN_INSTALL_SETTINGS = 23
    const val C_STATE_QUERY = 24
    const val C_OPEN_OVERLAY_SETTINGS = 25
    const val C_OPEN_APP_INFO = 26
    const val C_CRASH_LOG = 27
    const val C_MJPEG_START = 28
    const val C_MJPEG_STATUS = 29
    const val C_MJPEG_STOP = 30
    const val C_MJPEG_ROTATE = 31

    const val INSTALL_OK = 0
    const val INSTALL_CONFIRM_ON_TV = 1
    const val INSTALL_NEEDS_PERMISSION = 2
    const val INSTALL_FAILED = 3
}

/**
 * Encoder levels. Every level really differs in resolution, bitrate, keyframe interval
 * and H.264 profile, and the TV encoder is reconfigured when the level changes.
 */
enum class Quality(
    val label: String,
    val width: Int,
    val height: Int,
    val bitrate: Int,
    val fps: Int,
    val gopSeconds: Int,
    val avcProfile: Int,
    val avcLevel: Int
) {
    P1080("1080p", 1920, 1080, 6_000_000, 30, 1, 8, 0x210),
    P720("720p", 1280, 720, 3_000_000, 30, 1, 2, 0x1F0),
    P480("480p", 854, 480, 1_200_000, 30, 1, 1, 0x1E0);

    companion object {
        fun byName(name: String?): Quality? = entries.firstOrNull { it.name.equals(name, true) }
        fun byLabel(label: String?): Quality? = entries.firstOrNull { it.label.equals(label, true) }
        fun ordered(): List<Quality> = listOf(P480, P720, P1080)
    }
}

internal fun ByteBuffer.copyOut(): ByteArray {
    val dup = duplicate()
    val out = ByteArray(dup.remaining())
    dup.get(out)
    return out
}
