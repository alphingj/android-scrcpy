package com.gj.scrcpycontroller.scrcpy

/**
 * Stops a clipboard value applied from the target from being sent straight
 * back to the target by the controller's own clipboard listener.
 */
class ClipboardSyncGuard {
    private var appliedFromTarget: String? = null

    /** Call before writing target text into the controller clipboard. */
    fun onTargetApplied(text: String) {
        appliedFromTarget = text
    }

    /** True when local clipboard text should be sent to the target. */
    fun shouldSendLocal(text: String): Boolean {
        if (text.isEmpty()) return false
        if (text == appliedFromTarget) {
            appliedFromTarget = null
            return false
        }
        return true
    }
}
