package tech.mmarca.openwatch.wear

import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSensor
import tech.mmarca.openwatch.wear.vendor.Vendors
import tech.mmarca.openwatch.wearlink.WearLinkHardware

/** The debug protocol's device line: every sensor, the batching profile, and which Samsung sources are there. */
@RunWith(AndroidJUnit4::class)
class SensorReportTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `every sensor is listed with its wake-up flag and FIFO, and a watch without Samsung's sources says so`() {
        val sensors = shadowOf(app.getSystemService(SensorManager::class.java))
        sensors.addSensor(ShadowSensor.newInstance(Sensor.TYPE_HEART_RATE).also { shadowOf(it).setWakeUpFlag(true) })
        sensors.addSensor(ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER))

        val fields = SensorReport.fields(app, Vendors.sources(app, DebugProtocol.off()).facts()).toMap()

        val listed = (fields.getValue("sensors") as JSONArray).let { array -> List(array.length()) { array.get(it) as JSONObject } }
        assertEquals(
            mapOf(Sensor.STRING_TYPE_HEART_RATE to true, Sensor.STRING_TYPE_ACCELEROMETER to false),
            listed.associate { it.getString("type") to it.getBoolean("wakeUp") },
        )
        assertEquals(setOf("fifoReserved", "fifoMax"), listed.first().keys().asSequence().filter { it.startsWith("fifo") }.toSet())
        assertEquals(SensorReport.BATCHING_PROFILE, fields["batching"])
        assertEquals(false, fields["samsungPlatform"])
        assertNull(fields["samsungPlatformVersion"])
        assertEquals(false, fields["samsungHrRaw"])
        assertEquals(false, fields["samsungBedtimeSetting"])
        assertEquals(false, fields["googleSkinSensor"])
    }

    @Test
    fun `the report a phone asks for holds the watch, its sensors, what is registered and the vendor's facts, and nothing else`() {
        val sensors = shadowOf(app.getSystemService(SensorManager::class.java))
        sensors.addSensor(ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER))
        val port = AndroidSensorPort(app, DebugProtocol.off())
        val listener = object : android.hardware.SensorEventListener {
            override fun onSensorChanged(event: android.hardware.SensorEvent) = Unit

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        val batching = BatchingProfile.decide(port.hardware)
        port.register("sleepMinutes", listener, batching.motion.single(), BatchingProfile.ACCELEROMETER_SAMPLING_MICROS, batching.reportLatencyMicros, android.os.Handler(android.os.Looper.getMainLooper()))

        val report = SensorReport.report(app, port.hardware, batching, port.registrations, listOf("platform" to false, "version" to null))

        assertEquals(BatchingProfile.HUB_40S, report.device?.profile)
        assertEquals(listOf(Sensor.STRING_TYPE_ACCELEROMETER), report.sensors.map { it.type })
        assertEquals(
            listOf(WearLinkHardware.Registration("sleepMinutes", Sensor.STRING_TYPE_ACCELEROMETER, wakeUp = false, samplingMicros = 200_000, latencyMicros = 40_000_000)),
            report.registrations,
        )
        assertEquals(listOf(WearLinkHardware.Fact("platform", "false"), WearLinkHardware.Fact("version", "")), report.facts)
        // It reads back from its own lines: what the phone shows is what the watch built.
        assertEquals(report, WearLinkHardware.parse(WearLinkHardware.lines(report)))

        port.unregister(listener)
        assertEquals(emptyList<SensorPort.Registration>(), port.registrations)
    }

    @Test
    fun `a delay constant is reported as the period the platform turns it into`() {
        assertEquals(200_000, SensorReport.samplingMicros(SensorManager.SENSOR_DELAY_NORMAL))
        assertEquals(20_000, SensorReport.samplingMicros(SensorManager.SENSOR_DELAY_GAME))
        assertEquals(0, SensorReport.samplingMicros(SensorManager.SENSOR_DELAY_FASTEST))
        assertEquals(1_000_000, SensorReport.samplingMicros(1_000_000))
    }
}
