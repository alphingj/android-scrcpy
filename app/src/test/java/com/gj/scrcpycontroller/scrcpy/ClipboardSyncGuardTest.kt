package com.gj.scrcpycontroller.scrcpy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardSyncGuardTest {
    @Test
    fun skipsTheEchoOfTargetText() {
        val guard = ClipboardSyncGuard()
        guard.onTargetApplied("from target")
        assertFalse(guard.shouldSendLocal("from target"))
    }

    @Test
    fun sendsNewLocalText() {
        val guard = ClipboardSyncGuard()
        guard.onTargetApplied("from target")
        assertTrue(guard.shouldSendLocal("from controller"))
    }

    @Test
    fun skipsEmptyText() {
        assertFalse(ClipboardSyncGuard().shouldSendLocal(""))
    }

    @Test
    fun echoIsConsumedOnce() {
        val guard = ClipboardSyncGuard()
        guard.onTargetApplied("same")
        assertFalse(guard.shouldSendLocal("same"))
        assertTrue(guard.shouldSendLocal("same"))
    }
}
