package tech.mmarca.openwatch.wear

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler

/**
 * How the batched recorders reach the watch's sensors: by the facts of the
 * sensor they were given ([BatchingProfile]), not by asking the platform for
 * a default themselves. One place registers, so one place knows what is
 * registered, and a test drives a recorder through a port of its own.
 */
internal interface SensorPort {
    /** The watch's sensor list, read once. */
    val hardware: WatchHardware

    /**
     * Registers [listener] for [sensor] under [tag], the recorder's name in the debug protocol.
     * [sampling] is microseconds or a `SensorManager.SENSOR_DELAY_*` constant; [latencyMicros] is 0
     * for an unbatched registration. False when the platform refused; a revoked grant throws.
     */
    fun register(tag: String, listener: SensorEventListener, sensor: SensorFacts, sampling: Int, latencyMicros: Int, handler: Handler): Boolean

    fun unregister(listener: SensorEventListener)

    /** Asks for [listener]'s buffered readings now. False for a listener with no sensor registered. */
    fun flush(listener: SensorEventListener): Boolean
}

/** [SensorPort] over the platform's `SensorManager`. Reads the sensor list and the package manager when built. */
internal class AndroidSensorPort(context: Context, private val debug: DebugProtocol) : SensorPort {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    /** The list as read; [SensorFacts.index] is a place in it. */
    private val sensors: List<Sensor> = sensorManager?.getSensorList(Sensor.TYPE_ALL).orEmpty()

    override val hardware: WatchHardware = WatchHardware(
        sensors = sensors.mapIndexed(::factsOf),
        gps = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS),
    )

    override fun register(tag: String, listener: SensorEventListener, sensor: SensorFacts, sampling: Int, latencyMicros: Int, handler: Handler): Boolean {
        val found = sensors.getOrNull(sensor.index) ?: return false
        val registered = sensorManager?.registerListener(listener, found, sampling, latencyMicros, handler) == true
        if (registered) debug.registered(tag, found, sampling, latencyMicros)
        return registered
    }

    override fun unregister(listener: SensorEventListener) {
        sensorManager?.unregisterListener(listener)
    }

    override fun flush(listener: SensorEventListener): Boolean = sensorManager?.flush(listener) == true

    private fun factsOf(index: Int, sensor: Sensor) = SensorFacts(
        index = index,
        type = sensor.stringType.orEmpty(),
        wakeUp = sensor.isWakeUpSensor,
        fifoMax = sensor.fifoMaxEventCount,
        fifoReserved = sensor.fifoReservedEventCount,
        mode = sensor.reportingMode,
        minDelayMicros = sensor.minDelay,
        maxDelayMicros = sensor.maxDelay,
        name = sensor.name.orEmpty(),
        vendor = sensor.vendor.orEmpty(),
        version = sensor.version,
    )
}
