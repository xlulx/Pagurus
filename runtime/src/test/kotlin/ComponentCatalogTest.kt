package io.github.xlulx.pagurus.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ComponentCatalogTest {
    private val sha = "a".repeat(64)

    private fun catalog(vararg entries: Pair<String, String>, schema: Int = 1) =
        """{"schema": $schema, "components": {${entries.joinToString(",") { (k, v) -> "\"$k\": $v" }}}}"""

    private fun entry(version: String = "2", url: String = "https://x/r-2.tar.xz", size: Long = 10, minApp: Long = 1, hash: String = sha) =
        """{"version": "$version", "url": "$url", "sha256": "$hash", "size": $size, "minAppVersionCode": $minApp}"""

    @Test
    fun `parses components`() {
        val parsed = ComponentCatalog.parse(catalog("rootfs" to entry()), appVersionCode = 1)
        assertEquals(Component("rootfs", "2", "https://x/r-2.tar.xz", sha, 10, 1), parsed["rootfs"])
        assertEquals("r-2.tar.xz", parsed.getValue("rootfs").fileName)
    }

    @Test
    fun `skips malformed entries and ones for newer apps`() {
        val parsed = ComponentCatalog.parse(
            catalog(
                "http" to entry(url = "http://x/r"),
                "nohash" to entry(hash = "xyz"),
                "empty" to entry(size = 0),
                "newer" to entry(minApp = 10203),
                "ok" to entry(),
            ),
            appVersionCode = 10000,
        )
        assertEquals(setOf("ok"), parsed.keys)
    }

    @Test
    fun `hashes are compared in lower case`() {
        val parsed = ComponentCatalog.parse(catalog("rootfs" to entry(hash = "A".repeat(64))), 1)
        assertEquals("a".repeat(64), parsed.getValue("rootfs").sha256)
    }

    @Test
    fun `an unknown schema is an error`() {
        assertThrows(IOException::class.java) { ComponentCatalog.parse(catalog(schema = 2), 1) }
    }

    @Test
    fun `the built-in rootfs is well formed`() {
        val rootfs = ComponentCatalog.BUILT_IN_ROOTFS
        assertTrue(rootfs.url.startsWith("https://") && rootfs.sha256.length == 64 && rootfs.size > 0)
    }
}
