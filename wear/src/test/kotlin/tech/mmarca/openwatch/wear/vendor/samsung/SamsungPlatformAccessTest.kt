package tech.mmarca.openwatch.wear.vendor.samsung

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The platform's refusal outlives the process that saw it, and the first delivery after it ends it. */
@RunWith(AndroidJUnit4::class)
class SamsungPlatformAccessTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `a refusal is kept across a restart until the platform serves again`() {
        val access = SamsungPlatformAccess(app)
        assertFalse(access.refused.value)

        access.refusedNow()
        assertTrue(access.refused.value)
        // The next process reads the same file: the morning after a refused night.
        assertTrue(SamsungPlatformAccess(app).refused.value)

        access.served()
        assertFalse(access.refused.value)
        assertFalse(SamsungPlatformAccess(app).refused.value)
    }
}
