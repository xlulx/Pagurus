package io.github.xlulx.pagurus.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnvironmentPromptTest {
    private val text = EnvironmentPrompt.text(EnvironmentPrompt.Info(appVersion = "0.2.0", androidVersion = "14 (API 34)"))

    @Test
    fun `names the app and Android versions`() {
        assertTrue(text, text.contains("Pagurus 0.2.0"))
        assertTrue(text, text.contains("Android 14 (API 34)"))
    }

    @Test
    fun `explains the limits the agent would otherwise get wrong`() {
        for (topic in listOf("proot", "sudo", "systemd", "Docker", "localhost", "Hard links", "apt", "venv", "Node.js")) {
            assertTrue("missing $topic", text.contains(topic))
        }
    }

    @Test
    fun `is plain text without margin markers or leading indentation`() {
        assertFalse(text.lines().any { it.startsWith("|") || it.startsWith(" ") })
        assertTrue(text.startsWith("# Environment"))
    }
}
