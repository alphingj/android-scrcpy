package com.gj.scrcpycontroller.net

/** Delays between automatic reconnect attempts for a dropped TCP session. */
object ReconnectPolicy {
    private val DELAYS_MS = longArrayOf(1_000L, 2_000L, 4_000L)

    val maxAttempts: Int get() = DELAYS_MS.size

    /** Delay before [attempt] (1-based), or null when attempts are exhausted. */
    fun delayBefore(attempt: Int): Long? = DELAYS_MS.getOrNull(attempt - 1)
}
