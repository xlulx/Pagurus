package io.github.xlulx.pagurus.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairingCodeTest {
    @Test
    fun `six digits pass, spaces and dashes aside`() {
        assertEquals("123456", PairingCode.parse("123456"))
        assertEquals("123456", PairingCode.parse(" 123 456\n"))
        assertEquals("123456", PairingCode.parse("123-456"))
    }

    @Test
    fun `anything else is no code`() {
        assertNull(PairingCode.parse(null))
        assertNull(PairingCode.parse(""))
        assertNull(PairingCode.parse("12345"))
        assertNull(PairingCode.parse("1234567"))
        assertNull(PairingCode.parse("12345a"))
    }
}
