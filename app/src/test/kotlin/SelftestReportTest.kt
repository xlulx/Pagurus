package io.github.xlulx.pagurus

import io.github.xlulx.pagurus.ui.SelftestReport
import org.junit.Assert.assertEquals
import org.junit.Test

class SelftestReportTest {
    private val header = "Pagurus self-test: backend proot-fastpath, rootfs 4, app 0.2.2"

    @Test
    fun `all passed is one line under the header`() {
        val output = "$header\nPASS  env: umask is 022\nSKIP  fastpath: turned off in Settings\nAll checks passed.\n"
        assertEquals("$header\nAll checks passed.", SelftestReport.summary(output, 0))
    }

    @Test
    fun `only failed checks are shown, with their output`() {
        val output = """
            |$header
            |PASS  env: umask is 022
            |FAIL  dpkg: install
            |      dpkg: error: requested operation requires superuser privilege
            |PASS  dpkg: no backups left
            |FAIL  dpkg: verify
            |      expected '', got 'x'
            |      second line
            |SKIP  fastpath: turned off in Settings
            |Some checks failed.
            |""".trimMargin()
        assertEquals(
            """
            |$header
            |FAIL  dpkg: install
            |      dpkg: error: requested operation requires superuser privilege
            |FAIL  dpkg: verify
            |      expected '', got 'x'
            |      second line
            """.trimMargin(),
            SelftestReport.summary(output, 1),
        )
    }

    @Test
    fun `a test that did not finish says so`() {
        val output = "$header\nFAIL  git: init and commit\n      boom\nPASS  git: local clone\n"
        assertEquals(
            "$header\nFAIL  git: init and commit\n      boom\nThe test did not finish in 180 s.",
            SelftestReport.summary(output, null),
        )
    }

    @Test
    fun `an error that is not a check shows all the output`() {
        assertEquals(
            "/bin/sh: /usr/local/bin/pagurus-selftest: not found\n[exit: 127]",
            SelftestReport.summary("/bin/sh: /usr/local/bin/pagurus-selftest: not found\n", 127),
        )
    }
}
