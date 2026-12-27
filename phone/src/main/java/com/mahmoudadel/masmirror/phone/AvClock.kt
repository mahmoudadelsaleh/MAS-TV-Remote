package com.mahmoudadel.masmirror.phone

/**
 * The TV's clock as the phone last saw it.
 *
 * Video frames carry the TV's own timestamp and audio frames carry the same clock, so the
 * phone can line sound up against the picture without syncing two clocks: it keeps the
 * last video timestamp and advances it with wall time, which also covers a static screen
 * that produces no frames at all.
 */
object AvClock {
    @Volatile private var baseTs = 0L
    @Volatile private var baseWall = 0L

    fun onVideoFrame(tsNanos: Long) {
        if (tsNanos <= 0) return
        baseTs = tsNanos
        baseWall = System.nanoTime()
    }

    /** Current position on the TV clock, or 0 while no frame has arrived yet. */
    fun now(): Long {
        val base = baseTs
        if (base == 0L) return 0L
        return base + (System.nanoTime() - baseWall)
    }
}
