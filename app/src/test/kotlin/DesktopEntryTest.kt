package io.github.xlulx.pagurus

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DesktopEntryTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun `only test builds open the desktop`() {
        assertEquals(BuildConfig.FLAVOR == "dev", DesktopEntry.opener(context) != null)
    }

    @Test
    fun `terminals get no desktop while the compositor is not running`() {
        assertNull(DesktopEntry.runtimeDir(context))
    }
}
