package com.gj.scrcpycontroller.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReconnectPolicyTest {
    @Test
    fun backoffDoublesUpToThreeAttempts() {
        assertEquals(1_000L, ReconnectPolicy.delayBefore(1))
        assertEquals(2_000L, ReconnectPolicy.delayBefore(2))
        assertEquals(4_000L, ReconnectPolicy.delayBefore(3))
        assertEquals(3, ReconnectPolicy.maxAttempts)
    }

    @Test
    fun stopsAfterTheLastAttempt() {
        assertNull(ReconnectPolicy.delayBefore(0))
        assertNull(ReconnectPolicy.delayBefore(4))
        assertNull(ReconnectPolicy.delayBefore(10))
    }
}
