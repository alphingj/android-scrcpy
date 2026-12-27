package com.gj.scrcpycontroller.scrcpy

data class VideoStats(
    val bytes: Long,
    val frames: Long,
)

data class Diagnostics(
    val width: Int,
    val height: Int,
    val fps: Double,
    val bitrateMbps: Double,
    val decoder: String?,
    val queueDepth: Int,
    val transport: String,
    val serverSha256: String,
)

/** Converts cumulative session counters into rates over a sampling window. */
object DiagnosticsMath {
    fun fps(framesInWindow: Long, elapsedMs: Long): Double =
        if (elapsedMs <= 0L) 0.0 else framesInWindow * 1000.0 / elapsedMs

    fun bitrateMbps(bytesInWindow: Long, elapsedMs: Long): Double =
        if (elapsedMs <= 0L) 0.0 else bytesInWindow * 8.0 / (elapsedMs * 1000.0)
}
