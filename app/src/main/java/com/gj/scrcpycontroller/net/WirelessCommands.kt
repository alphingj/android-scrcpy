package com.gj.scrcpycontroller.net

object WirelessCommands {
    private val SRC_IPV4 = Regex("""\bsrc\s+(\d{1,3}(?:\.\d{1,3}){3})""")
    private val INET_IPV4 = Regex("""\binet\s+(\d{1,3}(?:\.\d{1,3}){3})""")
    private val ANY_IPV4 = Regex("""\b(\d{1,3}(?:\.\d{1,3}){3})\b""")

    /**
     * Extracts the target's Wi-Fi IPv4 address from `ip -4 route`,
     * `ip -4 addr show wlan0`, or `getprop dhcp.wlan0.ipaddress` output.
     */
    fun parseTargetIpv4(output: String): String? {
        val candidates = sequence {
            SRC_IPV4.findAll(output).forEach { yield(it.groupValues[1]) }
            INET_IPV4.findAll(output).forEach { yield(it.groupValues[1]) }
            ANY_IPV4.findAll(output).forEach { yield(it.groupValues[1]) }
        }
        return candidates.firstOrNull(::isUsableIpv4)
    }

    private fun isUsableIpv4(value: String): Boolean {
        val parts = value.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4 || parts.any { it !in 0..255 }) return false
        if (parts[0] == 127 || parts[0] == 0) return false
        if (parts[0] == 169 && parts[1] == 254) return false
        if (parts[0] == 255) return false
        return true
    }
}
