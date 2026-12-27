package com.gj.scrcpycontroller.scrcpy

import org.junit.Assert.assertEquals
import org.junit.Test

class DiagnosticsMathTest {
    @Test
    fun computesFpsOverWindow() {
        assertEquals(30.0, DiagnosticsMath.fps(30, 1_000), 0.001)
        assertEquals(0.0, DiagnosticsMath.fps(30, 0), 0.0)
        assertEquals(60.0, DiagnosticsMath.fps(15, 250), 0.001)
    }

    @Test
    fun computesBitrateOverWindow() {
        assertEquals(4.0, DiagnosticsMath.bitrateMbps(500_000, 1_000), 0.001)
        assertEquals(8.0, DiagnosticsMath.bitrateMbps(250_000, 250), 0.001)
        assertEquals(0.0, DiagnosticsMath.bitrateMbps(250_000, 0), 0.0)
    }
}
