package io.github.xlulx.pagurus.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class DeviceTest {
    @Test
    fun `counts the packages pm lists`() {
        assertEquals(2, Device.packageCount("package:com.example.one\npackage:com.example.two\n"))
        assertEquals(0, Device.packageCount(""))
        assertEquals(1, Device.packageCount("WARNING: something\npackage:android\n"))
    }

    @Test
    fun `only this device's services count`() {
        val own = InetAddress.getByName("192.168.1.20")
        val other = InetAddress.getByName("192.168.1.21")
        assertTrue(WirelessDebugging.isThisDevice(own, setOf(own)))
        assertTrue(WirelessDebugging.isThisDevice(InetAddress.getByName("127.0.0.1"), emptySet()))
        assertFalse(WirelessDebugging.isThisDevice(other, setOf(own)))
    }
}
