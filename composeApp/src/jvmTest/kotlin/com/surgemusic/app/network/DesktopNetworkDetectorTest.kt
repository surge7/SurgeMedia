package com.surgemusic.app.network

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The pure per-OS classifiers of [DesktopNetworkMonitor] against recorded probe outputs
 * (macOS route + networksetup, Windows PowerShell PhysicalMediaType, Linux
 * /proc/net/route) — the Wi-Fi-only gate's parsing layer, no subprocesses in the test.
 */
class DesktopNetworkDetectorTest {

    @Test
    fun macWifiIsUnmetered() {
        val route = "   route to: default\n   interface: en0\n"
        val ports = """
            Hardware Port: Wi-Fi
            Device: en0
            Ethernet Address: aa:bb:cc:dd:ee:ff

            Hardware Port: Thunderbolt Ethernet
            Device: en5
        """.trimIndent()
        assertEquals(true, classifyMacInterface(route, ports))
    }

    @Test
    fun macEthernetIsUnmetered() {
        val route = "   interface: en5\n"
        val ports = """
            Hardware Port: Wi-Fi
            Device: en0

            Hardware Port: Thunderbolt Ethernet
            Device: en5
        """.trimIndent()
        assertEquals(true, classifyMacInterface(route, ports))
    }

    @Test
    fun macBluetoothPanIsMetered() {
        val route = "   interface: bridge0\n"
        val ports = """
            Hardware Port: Wi-Fi
            Device: en0

            Hardware Port: Bluetooth PAN
            Device: bridge0
        """.trimIndent()
        assertEquals(false, classifyMacInterface(route, ports))
    }

    @Test
    fun macUnmatchedDeviceOrMissingRouteIsUnknown() {
        assertEquals(null, classifyMacInterface("   interface: en9\n", "Hardware Port: Wi-Fi\nDevice: en0\n"))
        assertEquals(null, classifyMacInterface("no interface line\n", "Hardware Port: Wi-Fi\nDevice: en0\n"))
        assertEquals(null, classifyMacInterface("   interface: en0\n", null))
    }

    @Test
    fun windowsMediaTypes() {
        assertEquals(true, classifyWindowsMediaType("Native802.11\n"))
        assertEquals(true, classifyWindowsMediaType("802.3\n"))
        assertEquals(false, classifyWindowsMediaType("\n"))
        assertEquals(null, classifyWindowsMediaType(null))
        assertEquals(false, classifyWindowsMediaType("Wide Area Network (WAN)\n"))
    }

    @Test
    fun linuxWifiAndEthernetAreUnmetered() {
        val routes = """
            Iface	Destination	Gateway	Flags	RefCnt	Use	Metric	Mask	MTU	Window	IRTT
            wlan0	00000000	C0A80101	0003	0	0	600	00000000	0	0	0
            eth0	C0A80100	00000000	0001	0	0	100	C0FFFFFF	0	0	0
        """.trimIndent()
        assertEquals(true, classifyLinuxRoute(routes) { it == "wlan0" })
        assertEquals(true, classifyLinuxRoute(routes) { false })
    }

    @Test
    fun linuxCellularAndNoRouteAreMetered() {
        val ppp = """
            Iface	Destination	Gateway	Flags	RefCnt	Use	Metric	Mask	MTU	Window	IRTT
            ppp0	00000000	10.64.64.64	0003	0	0	0	00000000	0	0	0
        """.trimIndent()
        assertEquals(false, classifyLinuxRoute(ppp) { false })
        val none = "Iface\tDestination\tGateway\tFlags\tRefCnt\tUse\tMetric\tMask\tMTU\tWindow\tIRTT\n"
        assertEquals(false, classifyLinuxRoute(none) { true })
    }
}
