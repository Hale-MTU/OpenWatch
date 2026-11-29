package tech.mmarca.openwatch.wear.sources

import android.os.Handler
import tech.mmarca.openwatch.wear.BodyComposition
import tech.mmarca.openwatch.wear.BodyCompositionRun

/**
 * A measurement the watch takes at night on request, or streams while asked:
 * SpO2's spot readings ([Spo2Reading]), the skin temperature's points
 * ([SkinReading]). The recorder ([Spo2Recorder], [SkinTemperatureRecorder])
 * owns the schedule, the wake lock and the store; a source delivers between
 * [start] and [stop], on the handler it was started with.
 *
 * Implementations, chosen in [WearGraph]: skin temperature rides the raw
 * `com.google.sensor.skin_temperature` sensor on a Pixel Watch
 * ([SensorSkinTemperatureSource]) and the Samsung Health Platform's tracker
 * (`vendor/samsung/SamsungSpotSource`) elsewhere; SpO2, whose red and infrared
 * channels stay closed to ordinary apps, has only the Samsung tracker.
 */
internal interface SpotSource<T> {

    /** Whether this watch can serve the source at all. */
    val isAvailable: Boolean

    /** Starts delivering to [sink]. False when the source refused. */
    fun start(handler: Handler, sink: Sink<T>): Boolean

    /** Stops delivering; safe to call when not started. */
    fun stop()

    interface Sink<T> {
        fun onReadings(readings: List<T>)

        /** The source failed, and why. */
        fun onError(failure: SourceFailure)
    }

    companion object {
        /** The source of a watch that has none: never available, and it refuses every start. */
        fun <T> absent(): SpotSource<T> = object : SpotSource<T> {
            override val isAvailable = false

            override fun start(handler: Handler, sink: Sink<T>) = false

            override fun stop() = Unit
        }
    }
}

/** Why a source, or one of the Samsung platform's trackers, failed. */
internal enum class SourceFailure {
    /**
     * The Samsung Health Platform refused this app (its error 1): its Developer Mode is off,
     * and Samsung has not approved the app. The wearer lifts it on the watch, in the platform's
     * own settings; see `docs/engineering/samsung-health-and-privacy.md`.
     */
    NOT_PERMITTED,

    /** Anything else: a missing permission, another platform error, the platform gone. */
    OTHER,
}

/** One SpO2 reading: [percent] once the measurement completed with a plausible value, [moving] when the arm spoiled it. */
internal class Spo2Reading(val epochMillis: Long, val percent: Int?, val bpm: Int, val moving: Boolean)

/** One ECG sample: its voltage (NaN for none) and, on the points that say so, whether both electrodes are touched. */
internal class EcgSample(val millivolts: Float, val touching: Boolean?)

/** One body composition point as [BodyCompositionRun] reads it, and its [result] on the point that carries one. */
internal class BodyCompositionReading(val point: BodyCompositionRun.Point, val result: BodyComposition?)

/** One skin temperature point, skin and ambient; [measured] is false for a point the sensor flagged. */
internal class SkinReading(val epochMillis: Long, val skinCelsius: Float, val ambientCelsius: Float, val measured: Boolean)
