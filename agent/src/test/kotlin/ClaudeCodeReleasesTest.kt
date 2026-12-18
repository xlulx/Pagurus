package io.github.xlulx.pagurus.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClaudeCodeReleasesTest {
    private val manifest = """
        {"version":"2.1.352","platforms":{
          "linux-arm64":{"checksum":"a","size":343139912},
          "linux-x64":{"checksum":"b","size":319918768},
          "linux-arm64-musl":{"checksum":"c","size":334525464}
        }}
    """.trimIndent()

    @Test
    fun `the download's size is Debian's glibc build for the device`() {
        assertEquals(343139912L, ClaudeCode.manifestSize(manifest, "aarch64"))
        assertEquals(319918768L, ClaudeCode.manifestSize(manifest, "x86_64"))
    }

    @Test
    fun `an unknown device or manifest gives no size`() {
        assertNull(ClaudeCode.manifestSize(manifest, "armv7l"))
        assertNull(ClaudeCode.manifestSize("""{"platforms":{}}""", "aarch64"))
        assertNull(ClaudeCode.manifestSize("""{"platforms":{"linux-arm64":{"size":0}}}""", "aarch64"))
    }
}
