package io.github.xlulx.pagurus.runtime

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GuestUserTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun rootfs(passwd: String, home: Boolean = true, sudo: Boolean = true): File = tmp.newFolder().apply {
        File(this, "etc").mkdirs()
        File(this, "etc/passwd").writeText(passwd)
        if (home) File(this, "home/pagurus").mkdirs()
        if (sudo) File(this, "usr/bin/sudo").apply { parentFile!!.mkdirs(); writeText("") }
    }

    @Test
    fun `a rootfs with the user, its home and sudo runs as the user`() {
        val passwd = "root:x:0:0:root:/root:/bin/bash\npagurus:x:1000:1000:Pagurus:/home/pagurus:/bin/bash\n"
        assertEquals(GuestUser.PAGURUS, GuestUser.of(rootfs(passwd)))
    }

    @Test
    fun `the home is the one programs get`() {
        fun home(field: String, folder: String? = null, default: Boolean = true) = GuestUser.of(
            rootfs("pagurus:x:1000:1000::$field:/bin/bash\n", home = default).also { if (folder != null) File(it, folder).mkdirs() },
        )
        assertEquals(GuestUser("pagurus", "/srv/me"), home("/srv/me/", "srv/me"))
        assertEquals(GuestUser("pagurus", "/srv/me"), home("/srv/me", "srv/me", default = false))
        assertEquals(GuestUser("pagurus", "/sdcard/me"), home("/sdcard/me"))
        for (none in listOf("", "/", "relative")) assertEquals(GuestUser.PAGURUS, home(none))
        assertEquals(GuestUser.PAGURUS, GuestUser.of(rootfs("pagurus:x\n")))
        assertEquals(GuestUser.ROOT, home("/srv/me", default = false))
    }

    @Test
    fun `older rootfs run as root`() {
        assertEquals(GuestUser.ROOT, GuestUser.of(rootfs("root:x:0:0:root:/root:/bin/bash\n")))
        assertEquals(GuestUser.ROOT, GuestUser.of(rootfs("pagurus:x:1000:1000::/home/pagurus:/bin/bash\n", sudo = false)))
        assertEquals(GuestUser.ROOT, GuestUser.of(rootfs("pagurus:x:1000:1000::/home/pagurus:/bin/bash\n", home = false)))
        assertEquals(GuestUser.ROOT, GuestUser.of(rootfs("pagurusx:x:1000:1000::/home/pagurus:/bin/bash\n")))
        assertEquals(GuestUser.ROOT, GuestUser.of(tmp.newFolder()))
    }
}
