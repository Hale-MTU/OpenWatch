package tech.mmarca.openwatch.wear.workout

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import java.io.File
import java.io.IOException
import java.util.zip.GZIPOutputStream
import tech.mmarca.openwatch.wear.DebugProtocol
import tech.mmarca.openwatch.wear.SensorTime

/**
 * The raw accelerometer and gyroscope of one workout at 50 Hz, in a file of its own: a run's dynamics are worked
 * out from it once the run ends ([SportAnalysisJob]), which deletes it, unless the `record_motion` setting keeps it
 * for study. One gzip CSV a workout in `files/motion/`, `epochMillis,sensor,x,y,z` with `a` for the accelerometer
 * (m/s²) and `g` for the gyroscope (rad/s); of the kept ones, the newest [KEEP] stay. It never leaves the watch by itself: a
 * kept one is read with adb (`run-as`). Runs on the handler it is started with.
 */
internal class MotionLog(private val context: Context, private val debug: DebugProtocol) : SensorEventListener {

    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private var out: GZIPOutputStream? = null

    /** The file being written, or written once [stop] closed it; null before [start] or when it could not be opened. */
    var file: File? = null
        private set
    private var rows = 0L

    /**
     * Starts writing `motion-[startMillis].csv.gz`; false when there is no file or no sensor to read. Without
     * [keepOld] the files before it go: a kept one is for study, any other is one a killed process left behind.
     * Without [gyroscope] only the accelerometer is read (a swim's analysis needs no more).
     */
    fun start(handler: Handler, startMillis: Long, keepOld: Boolean, gyroscope: Boolean = true): Boolean {
        val dir = File(context.filesDir, DIR).apply { mkdirs() }
        prune(dir, keep = if (keepOld) KEEP - 1 else 0)
        val target = File(dir, "motion-$startMillis.csv.gz")
        val stream = try {
            // Sync-flushed now and then: a process killed mid-workout leaves a file readable up to the last flush.
            GZIPOutputStream(target.outputStream().buffered(), true)
        } catch (e: IOException) {
            debug.event("Motion", "openFailed", "error" to e.javaClass.simpleName)
            return false
        }
        out = stream
        file = target
        stream.write("epochMillis,sensor,x,y,z\n".toByteArray())
        var any = false
        for (type in listOfNotNull(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE.takeIf { gyroscope })) {
            val sensor = sensors.getDefaultSensor(type) ?: continue
            if (sensors.registerListener(this, sensor, PERIOD_MICROS, 0, handler)) {
                debug.registered("motionLog", sensor, PERIOD_MICROS, 0)
                any = true
            }
        }
        if (!any) stop()
        return any
    }

    fun stop() {
        sensors.unregisterListener(this)
        val stream = out ?: return
        out = null
        try {
            stream.close()
        } catch (e: IOException) {
            debug.event("Motion", "closeFailed", "error" to e.javaClass.simpleName)
        }
        debug.event("Motion", "closed", "rows" to rows)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val stream = out ?: return
        if (event.values.size < AXES) return
        val at = SensorTime.epochMillisOf(event.timestamp)
        val tag = if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) 'a' else 'g'
        try {
            stream.write("$at,$tag,${event.values[0]},${event.values[1]},${event.values[2]}\n".toByteArray())
            rows++
            if (rows % FLUSH_ROWS == 0L) stream.flush()
        } catch (e: IOException) {
            debug.event("Motion", "writeFailed", "error" to e.javaClass.simpleName)
            stop()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun prune(dir: File, keep: Int) {
        dir.listFiles { file -> file.name.startsWith("motion-") }?.sortedByDescending { it.name }?.drop(keep)?.forEach { it.delete() }
    }

    private companion object {
        const val DIR = "motion"
        const val AXES = 3
        const val PERIOD_MICROS = 20_000
        const val KEEP = 10

        /** About ten seconds of both sensors at 50 Hz. */
        const val FLUSH_ROWS = 1_000L
    }
}
