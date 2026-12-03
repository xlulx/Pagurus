package io.github.xlulx.pagurus.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class SharedStorageTest {
    private val dir = File("/storage/emulated/0")

    @Test
    fun `shared storage is bound at sdcard only when turned on and allowed`() {
        assertEquals("/storage/emulated/0:/sdcard", SharedStorage.bind(enabled = true, granted = true, dir = dir))
        assertNull(SharedStorage.bind(enabled = true, granted = false, dir = dir))
        assertNull(SharedStorage.bind(enabled = false, granted = true, dir = dir))
        assertNull(SharedStorage.bind(enabled = false, granted = false, dir = dir))
    }
}
