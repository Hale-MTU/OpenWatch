package tech.mmarca.openwatch.wear

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorEventListener2
import android.os.Handler
import android.os.SystemClock
import java.time.Duration
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensor

/**
 * A watch's sensors for a test of a recorder: [hardware] is what the watch
 * lists, every registration is kept, and an event is delivered on the handler
 * the recorder registered with, as the platform does, with the test waiting
 * for that thread. So a recorder runs on its own thread, as on a watch, and a
 * test still reads what it did in order.
 */
internal class FakeSensorPort(override val hardware: WatchHardware) : SensorPort {

    class Held(val tag: String, val listener: SensorEventListener, val sensor: SensorFacts, val sampling: Int, val latencyMicros: Int, val handler: Handler)

    /** What is registered now, and every registration ever made, in order. */
    val held = ArrayList<Held>()
    val history = ArrayList<Held>()

    /** The listeners asked for their buffered readings, in order. */
    val flushed = ArrayList<SensorEventListener>()

    /** Set to refuse every registration, as a watch that revoked the sensor would. */
    var refuses = false

    override val registrations: List<SensorPort.Registration>
        get() = synchronized(held) { held.map { SensorPort.Registration(it.tag, it.sensor, it.sampling, it.latencyMicros) } }

    override fun register(tag: String, listener: SensorEventListener, sensor: SensorFacts, sampling: Int, latencyMicros: Int, handler: Handler): Boolean {
        if (refuses) return false
        val registration = Held(tag, listener, sensor, sampling, latencyMicros, handler)
        synchronized(held) {
            held += registration
            history += registration
        }
        return true
    }

    override fun unregister(listener: SensorEventListener) {
        synchronized(held) { held.removeAll { it.listener === listener } }
    }

    override fun flush(listener: SensorEventListener): Boolean {
        val registered = synchronized(held) { held.any { it.listener === listener } }
        if (registered) synchronized(flushed) { flushed += listener }
        return registered
    }

    /** The registration [tag] holds now. */
    fun of(tag: String): Held = synchronized(held) { held.last { it.tag == tag } }

    /**
     * The last registration [tag] made, held now or not: for the handler of a run whose thread may
     * already have unregistered it (a switch to the vendor's motion does so on its own thread).
     */
    fun lastOf(tag: String): Held = synchronized(held) { history.last { it.tag == tag } }

    /** Hands [values] to the listener registered under [tag], stamped now, and waits until its thread has taken them. */
    fun deliver(tag: String, sensorType: Int, vararg values: Float) {
        val registration = of(tag)
        val event: SensorEvent = SensorEventBuilder.newBuilder()
            .setSensor(ShadowSensor.newInstance(sensorType))
            .setValues(values)
            .setTimestamp(SystemClock.elapsedRealtimeNanos())
            .build()
        registration.handler.post { registration.listener.onSensorChanged(event) }
        settle(registration.handler)
    }

    /** Tells the listener under [tag] its flush is done, as the platform does once its buffer is handed over. */
    fun completeFlush(tag: String) {
        val registration = of(tag)
        registration.handler.post { (registration.listener as SensorEventListener2).onFlushCompleted(null as Sensor?) }
        settle(registration.handler)
    }

    /** Waits until [handler]'s thread has run what is due; [after] lets that much time pass first. */
    fun settle(handler: Handler, after: Duration = Duration.ZERO) {
        if (after.isZero) shadowOf(handler.looper).idle() else shadowOf(handler.looper).idleFor(after)
    }
}
