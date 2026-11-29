package tech.mmarca.openwatch.wear

import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The flush every batched sensor gets at a heart rate wake-up: who is asked,
 * that a cycle is not asked twice, and what ends one.
 */
@RunWith(AndroidJUnit4::class)
class SensorWakeSyncTest {

    private class Member : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) = Unit

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val hardware = WatchHardware(
        listOf(SensorFacts(0, WatchHardware.ACCELEROMETER, wakeUp = false, fifoMax = 300), SensorFacts(1, WatchHardware.PRESSURE, wakeUp = false, fifoMax = 300)),
    )
    private val port = FakeSensorPort(hardware)
    private val sync = SensorWakeSync(app, DebugProtocol.off(), port)
    private val handler = Handler(Looper.getMainLooper())

    private val accelerometer = Member().also { port.register("accel", it, hardware.sensors[0], 200_000, 40_000_000, handler) }
    private val barometer = Member().also { port.register("baro", it, hardware.sensors[1], 1_000_000, 40_000_000, handler) }

    /** A recorder that joined but holds no sensor now, as the step counter of a watch without one. */
    private val idle = Member()

    @After
    fun release() = sync.release()

    @Test
    fun `every wake-up runs the wake listeners, inside a cycle and with no member too`() {
        var runs = 0
        val listener = Runnable { runs++ }
        sync.onEachWake(listener)

        sync.onWake()
        assertEquals("no member: the cycle is empty, the listener still runs", 1, runs)

        sync.join(accelerometer)
        sync.onWake()
        // A batch inside a cycle that is still waiting for its flush: time still passes.
        sync.onWake()
        assertEquals(3, runs)

        sync.removeWakeListener(listener)
        sync.onWake()
        assertEquals(3, runs)
    }

    @Test
    fun `a wake-up asks every member that holds a sensor for its buffer, and none twice while they answer`() {
        listOf(accelerometer, barometer, idle).forEach(sync::join)

        sync.onWake()
        assertEquals(listOf<SensorEventListener>(accelerometer, barometer), port.flushed)

        // The next heart rate batch comes before the buffers were handed over: the cycle still runs.
        sync.onWake()
        assertEquals(2, port.flushed.size)

        sync.flushed(accelerometer)
        sync.onWake()
        assertEquals("one member has not answered yet", 2, port.flushed.size)

        sync.flushed(barometer)
        sync.onWake()
        assertEquals(listOf<SensorEventListener>(accelerometer, barometer, accelerometer, barometer), port.flushed)
    }

    @Test
    fun `a member that leaves is not waited for, and is not asked again`() {
        sync.join(accelerometer)
        sync.join(barometer)
        sync.onWake()

        sync.leave(barometer)
        sync.flushed(accelerometer)
        sync.onWake()

        assertEquals(listOf<SensorEventListener>(accelerometer, barometer, accelerometer), port.flushed)
    }

    @Test
    fun `with no member, or after the service let go, a wake-up asks nothing`() {
        sync.onWake()
        assertEquals(emptyList<SensorEventListener>(), port.flushed)

        sync.join(accelerometer)
        sync.release()
        sync.onWake()
        assertEquals(emptyList<SensorEventListener>(), port.flushed)
    }
}
