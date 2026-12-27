package com.gj.scrcpy.adb

import org.junit.Assert.assertEquals
import org.junit.Test

class ShellQuoteTest {
    @Test
    fun quotesPlainPath() {
        assertEquals("'/data/local/tmp/app.apk'", ShellQuote.quote("/data/local/tmp/app.apk"))
    }

    @Test
    fun escapesSingleQuotes() {
        assertEquals("'a'\\''b'", ShellQuote.quote("a'b"))
    }

    @Test
    fun keepsSpacesAndDollarInsideQuotes() {
        assertEquals("'/sdcard/my file \$x'", ShellQuote.quote("/sdcard/my file \$x"))
    }
}
