package tech.mmarca.openwatch.wear

import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSensor

/** The port over the platform's sensors: the watch's list as facts, and a registration by a fact's place in it. */
@RunWith(AndroidJUnit4::class)
class AndroidSensorPortTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val sensors = shadowOf(app.getSystemService(SensorManager::class.java))

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) = Unit

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    @Test
    fun `the watch's list is read as facts, each with its place, its type and whether it wakes the watch`() {
        sensors.addSensor(ShadowSensor.newInstance(Sensor.TYPE_HEART_RATE).also { shadowOf(it).setWakeUpFlag(true) })
        sensors.addSensor(ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER))

        val hardware = AndroidSensorPort(app, DebugProtocol.off()).hardware

        assertEquals(setOf(0, 1), hardware.sensors.map { it.index }.toSet())
        assertEquals(true, hardware.heartRate.wakeUp != null)
        assertEquals(null, hardware.heartRate.nonWakeUp)
        assertEquals(false, hardware.accelerometer.nonWakeUp?.wakeUp)
        assertFalse(hardware.barometer.isPresent)
        // What the batched recorders register by.
        val profile = BatchingProfile.decide(hardware)
        assertEquals(WatchHardware.HEART_RATE, profile.heartRate?.type)
        assertEquals(WatchHardware.ACCELEROMETER, profile.motion.single().type)
    }

    @Test
    fun `a registration reaches the sensor at the fact's place, and one for a place the list lacks is refused`() {
        sensors.addSensor(ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER))
        val port = AndroidSensorPort(app, DebugProtocol.off())
        val accelerometer = port.hardware.accelerometer.nonWakeUp!!
        val handler = Handler(Looper.getMainLooper())

        assertTrue(port.register("test", listener, accelerometer, 200_000, 40_000_000, handler))
        assertTrue(sensors.hasListener(listener))

        port.unregister(listener)
        assertFalse(sensors.hasListener(listener))
        assertFalse(port.register("test", listener, accelerometer.copy(index = 7), 200_000, 0, handler))
    }

    @Test
    fun `a listener may hold two sensors, and the report shows both registrations`() {
        sensors.addSensor(ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER))
        sensors.addSensor(ShadowSensor.newInstance(Sensor.TYPE_LINEAR_ACCELERATION))
        sensors.addSensor(ShadowSensor.newInstance(Sensor.TYPE_GRAVITY))
        val port = AndroidSensorPort(app, DebugProtocol.off())
        val handler = Handler(Looper.getMainLooper())

        val linear = port.hardware.linearAcceleration.nonWakeUp!!
        val gravity = port.hardware.gravity.nonWakeUp!!
        assertTrue(port.register("sleepMinutesLinear", listener, linear, 200_000, 40_000_000, handler))
        assertTrue(port.register("sleepMinutesGravity", listener, gravity, 200_000, 40_000_000, handler))
        assertEquals(listOf("sleepMinutesLinear", "sleepMinutesGravity"), port.registrations.map { it.tag })

        // A tag re-registered replaces itself, not its listener's other registrations.
        assertTrue(port.register("sleepMinutesLinear", listener, linear, 200_000, 0, handler))
        assertEquals(listOf("sleepMinutesLinear", "sleepMinutesGravity"), port.registrations.map { it.tag })
        assertEquals(0, port.registrations.first { it.tag == "sleepMinutesLinear" }.latencyMicros)

        port.unregister(listener)
        assertEquals(emptyList<SensorPort.Registration>(), port.registrations)
    }

    @Test
    fun `a watch with no sensors lists none`() {
        val port = AndroidSensorPort(app, DebugProtocol.off())

        assertEquals(WatchHardware.NONE.sensors, port.hardware.sensors)
        assertFalse(port.flush(listener))
    }
}
