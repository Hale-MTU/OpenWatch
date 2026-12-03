package tech.mmarca.openwatch.wear.vendor.samsung

import android.os.Handler
import tech.mmarca.openwatch.wear.DebugProtocol
import tech.mmarca.openwatch.wear.SensorTime
import tech.mmarca.openwatch.wear.sources.MotionSource
import tech.mmarca.openwatch.wear.sources.SourceFailure

/**
 * The Samsung Health Platform's continuous accelerometer (the SDK's `ACCELEROMETER_CONTINUOUS`,
 * `ACCELEROMETER` on the wire, under `ACTIVITY_RECOGNITION`). The platform reads the sensor in the
 * sensor hub and hands over 300 readings at 25 Hz every 12 seconds, screen on or off, so no reading
 * is lost while the processor sleeps (2026-12-03, Galaxy Watch7: 50 batches in 10 minutes with
 * the screen off, all 12.0 seconds apart). A reading is three integers, x, y and z, at 4096 to the g.
 *
 * Every [DECIMATION] readings are averaged into one, at the Android accelerometer's 6.25 Hz: the
 * minute's movement count and the features are tuned at that rate, and the hold's thresholds
 * read them.
 */
internal class SamsungMotionSource(
    private val feed: SamsungHeartRateFeed,
    private val debug: DebugProtocol,
) : MotionSource, SamsungHeartRateFeed.RawSubscriber {

    // On the handler's thread, which is where the feed delivers.
    private var sink: MotionSource.Sink? = null
    private var count = 0
    private var sumX = 0L
    private var sumY = 0L
    private var sumZ = 0L
    private var lastAt = 0L

    override fun start(handler: Handler, sink: MotionSource.Sink): Boolean {
        this.sink = sink
        count = 0
        if (feed.subscribeRaw(SamsungHealthPlatform.TRACKER_ACCELEROMETER, this, handler)) return true
        this.sink = null
        return false
    }

    override fun stop() {
        sink = null
        feed.unsubscribeRaw(SamsungHealthPlatform.TRACKER_ACCELEROMETER, this)
    }

    override fun onRawPoints(points: List<RawPoint>) {
        val target = sink ?: return
        debug.count("motion.batches")
        for (point in points) {
            if (point.ints.size < 3 || SensorTime.isStale(point.epochMillis)) continue
            debug.arrival("accel")
            sumX += point.ints[0]
            sumY += point.ints[1]
            sumZ += point.ints[2]
            lastAt = point.epochMillis
            if (++count < DECIMATION) continue
            val scale = count * COUNTS_PER_G
            target.onAcceleration(lastAt, sumX / scale, sumY / scale, sumZ / scale)
            count = 0
            sumX = 0
            sumY = 0
            sumZ = 0
        }
        target.onBatch()
    }

    override fun onError(failure: SourceFailure) {
        sink?.onFailed(failure.name.lowercase())
    }

    override fun onInterrupted() {
        sink?.onFailed("interrupted")
    }

    private companion object {
        /** 25 Hz to 6.25 Hz. */
        const val DECIMATION = 4

        /** The platform's raw scale: ±8 g in 16 bits. */
        const val COUNTS_PER_G = 4096.0
    }
}
