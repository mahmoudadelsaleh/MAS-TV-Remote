package com.mahmoudadel.masmirror.phone

/** Mirror of tv/src/main/java/com/mahmoudadel/masmirror/tv/Wire.kt. Keep the two in sync. */
object Wire {
    const val VIDEO_PORT = 47810
    const val CONTROL_PORT = 47811
    /** Fast mode: the TV app serves MJPEG on its own port, no pairing involved. */
    const val MJPEG_PORT = 47812
    /** Fast mode audio: the AAC stream on its own connection. */
    const val AUDIO_PORT = 47813
    const val SERVICE_TYPE = "_masmirror._tcp."

    const val T_VIDEO_CSD = 1
    const val T_VIDEO_FRAME = 2
    const val T_AUDIO_CSD = 3
    const val T_AUDIO_FRAME = 4
    const val T_STAT = 5
    const val T_PING = 6
    const val T_PONG = 7
    const val T_CMD = 8
    const val T_INFO = 9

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

    const val APP_LINK_START = "masmirror://start"
    const val APP_LINK_UPDATE = "masmirror://update"
    const val APP_LINK_MJPEG = "masmirror://mjpeg"
    fun settingsLink(screen: String) = "masmirror://settings?screen=$screen"
}

enum class Quality(
    val label: String,
    val width: Int,
    val height: Int,
    val bitrate: Int,
    val fps: Int,
    val gopSeconds: Int
) {
    P1080("1080p", 1920, 1080, 6_000_000, 30, 1),
    P720("720p", 1280, 720, 3_000_000, 30, 1),
    P480("480p", 854, 480, 1_200_000, 30, 1);

    companion object {
        fun byName(name: String?): Quality? = entries.firstOrNull { it.name.equals(name, true) }
        fun byLabel(label: String?): Quality? = entries.firstOrNull { it.label.equals(label, true) }
    }
}

/** Android key codes used by the remote panel. */
object Keys {
    const val DPAD_UP = 19
    const val DPAD_DOWN = 20
    const val DPAD_LEFT = 21
    const val DPAD_RIGHT = 22
    const val DPAD_CENTER = 23
    const val BACK = 4
    const val HOME = 3
    const val MENU = 82
    const val VOLUME_UP = 24
    const val VOLUME_DOWN = 25
    const val VOLUME_MUTE = 164
    const val POWER = 26
    const val MEDIA_PLAY_PAUSE = 85
    const val MEDIA_NEXT = 87
    const val MEDIA_PREVIOUS = 88
    const val SEARCH = 84
    const val ENTER = 66
    const val WAKEUP = 224
    const val TV_INPUT = 178
    const val INFO = 165
    const val SETTINGS = 176
    const val TV = 170
    const val GUIDE = 172
    const val CHANNEL_UP = 166
    const val CHANNEL_DOWN = 167
    const val MEDIA_STOP = 86
    const val MEDIA_REWIND = 89
    const val MEDIA_FAST_FORWARD = 90
}

/** Feature bits the phone asks for in the remote handshake. */
object Features {
    const val PING = 1 shl 0
    const val KEY = 1 shl 1
    const val IME = 1 shl 2
    const val VOICE = 1 shl 3
    const val POWER = 1 shl 5
    const val VOLUME = 1 shl 6
    const val APP_LINK = 1 shl 9
}
