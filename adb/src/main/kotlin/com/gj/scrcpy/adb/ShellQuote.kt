package com.gj.scrcpy.adb

/** Quotes one argument for adb shell (POSIX sh). */
object ShellQuote {
    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
