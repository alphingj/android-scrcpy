package com.gj.scrcpycontroller.input

import kotlin.math.min

/**
 * Maps view coordinates into target video coordinates while preserving the
 * video aspect ratio and ignoring letterbox (black bar) regions.
 *
 * [videoWidth] and [videoHeight] are the current session metadata dimensions,
 * so target rotation is handled automatically when the video size changes.
 */
object InputMapper {
    data class ContentRect(
        val left: Float,
        val top: Float,
        val width: Float,
        val height: Float,
    )

    data class Point(val x: Int, val y: Int)

    fun contentRect(
        viewWidth: Int,
        viewHeight: Int,
        videoWidth: Int,
        videoHeight: Int,
    ): ContentRect? {
        if (viewWidth <= 0 || viewHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) return null
        val scale = min(viewWidth.toFloat() / videoWidth, viewHeight.toFloat() / videoHeight)
        val contentWidth = videoWidth * scale
        val contentHeight = videoHeight * scale
        return ContentRect(
            left = (viewWidth - contentWidth) / 2f,
            top = (viewHeight - contentHeight) / 2f,
            width = contentWidth,
            height = contentHeight,
        )
    }

    /**
     * Returns null when the view point falls in the black bars outside the
     * video, otherwise the clamped target pixel coordinate.
     */
    fun map(
        viewX: Float,
        viewY: Float,
        viewWidth: Int,
        viewHeight: Int,
        videoWidth: Int,
        videoHeight: Int,
    ): Point? {
        val rect = contentRect(viewWidth, viewHeight, videoWidth, videoHeight) ?: return null
        if (viewX < rect.left || viewX >= rect.left + rect.width ||
            viewY < rect.top || viewY >= rect.top + rect.height
        ) {
            return null
        }
        val x = ((viewX - rect.left) / rect.width * videoWidth).toInt()
        val y = ((viewY - rect.top) / rect.height * videoHeight).toInt()
        return Point(
            x = x.coerceIn(0, videoWidth - 1),
            y = y.coerceIn(0, videoHeight - 1),
        )
    }

    /**
     * Maps a point while an active touch drags into the black bars by clamping
     * it to the closest video edge, so drag gestures are not cut short.
     */
    fun mapClamped(
        viewX: Float,
        viewY: Float,
        viewWidth: Int,
        viewHeight: Int,
        videoWidth: Int,
        videoHeight: Int,
    ): Point? {
        val rect = contentRect(viewWidth, viewHeight, videoWidth, videoHeight) ?: return null
        val clampedX = viewX.coerceIn(rect.left, rect.left + rect.width - 0.001f)
        val clampedY = viewY.coerceIn(rect.top, rect.top + rect.height - 0.001f)
        val x = ((clampedX - rect.left) / rect.width * videoWidth).toInt()
        val y = ((clampedY - rect.top) / rect.height * videoHeight).toInt()
        return Point(
            x = x.coerceIn(0, videoWidth - 1),
            y = y.coerceIn(0, videoHeight - 1),
        )
    }
}
