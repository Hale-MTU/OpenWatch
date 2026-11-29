package tech.mmarca.openwatch.wear.features.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The hardware screen's ViewModel: nothing is read until the screen is shown, and then once. */
class HardwareViewModelTest {

    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `the watch's lines are read once the screen collects them, not before`() {
        var reads = 0
        val vm = HardwareViewModel(read = { reads++; listOf("A watch", "Sensors: 0") }, io = Dispatchers.Unconfined, scope = scope)
        assertNull(vm.lines.value)
        assertEquals(0, reads)

        scope.launch { vm.lines.collect {} }

        assertEquals(listOf("A watch", "Sensors: 0"), vm.lines.value)
        assertEquals(1, reads)
    }
}
