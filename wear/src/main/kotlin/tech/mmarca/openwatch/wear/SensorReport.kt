package tech.mmarca.openwatch.wear

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import tech.mmarca.openwatch.wearlink.WearLinkHardware

/**
 * What this watch's sensors are, for the debug protocol: a `device` line at
 * each service start, so a report from a watch we do not have says what the
 * recorders' batching rests on there. Debuggable builds only, like the rest
 * of the protocol.
 *
 * - Every sensor: its type, name and vendor, its FIFO (reserved and maximum
 *   events; 0 is no batching at all) and whether it can wake the processor.
 * - The batching the recorders use ([BATCHING_PROFILE]). Each registration is
 *   also its own `registered` line ([DebugProtocol.registered]): the variant
 *   the recorder took, its sampling period and its report latency.
 * - What of its vendor's the watch has, as each vendor's package says it
 *   (`VendorSources.facts`): on a Samsung watch the Health Platform and its
 *   version, the raw PPG sensor the night HRV windows read, the bedtime-mode
 *   setting the sleep hold follows, and the diagnostics consent.
 */
internal object SensorReport {

    /** The batching the recorders use, by its name; [BatchingProfile] holds what it is. */
    const val BATCHING_PROFILE = BatchingProfile.HUB_40S

    /**
     * What the watch is built of and how the app listens to it, as the phone asks for it
     * (`GET_HW`) and the watch's own screen shows it: the sensor list, the batching, the
     * registrations in force and what of its vendor's the watch has. Structure only: nothing
     * here is a reading, a setting or a grant, and nothing names the wearer or this one watch.
     */
    fun report(
        context: Context,
        hardware: WatchHardware,
        batching: BatchingProfile,
        registrations: List<SensorPort.Registration>,
        vendorFacts: List<Pair<String, Any?>>,
    ): WearLinkHardware.Report {
        val app = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        return WearLinkHardware.Report(
            device = WearLinkHardware.Device(
                sdk = Build.VERSION.SDK_INT,
                appVersionCode = app?.longVersionCode ?: 0L,
                profile = batching.name,
                manufacturer = Build.MANUFACTURER.orEmpty(),
                model = Build.MODEL.orEmpty(),
                device = Build.DEVICE.orEmpty(),
                appVersionName = app?.versionName.orEmpty(),
            ),
            sensors = hardware.sensors.map {
                WearLinkHardware.Sensor(it.type, it.wakeUp, it.fifoReserved, it.fifoMax, it.minDelayMicros, it.maxDelayMicros, it.mode, it.version, it.name, it.vendor)
            },
            registrations = registrations.map {
                WearLinkHardware.Registration(it.tag, it.sensor.type, it.sensor.wakeUp, it.samplingMicros, it.latencyMicros)
            },
            facts = vendorFacts.map { (key, value) -> WearLinkHardware.Fact(key, value?.toString().orEmpty()) },
        )
    }

    /** The `device` line's fields. Reads the sensor list and the package manager: cheap, but not for the main thread of a screen. */
    fun fields(context: Context, vendorFacts: List<Pair<String, Any?>> = emptyList()): Array<Pair<String, Any?>> {
        val sensors = (context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.getSensorList(Sensor.TYPE_ALL).orEmpty()
        return arrayOf(
            "manufacturer" to Build.MANUFACTURER,
            "model" to Build.MODEL,
            "sdk" to Build.VERSION.SDK_INT,
            "batching" to BATCHING_PROFILE,
            "sensors" to JSONArray().apply { sensors.forEach { put(describe(it)) } },
            *vendorFacts.toTypedArray(),
        )
    }

    /** One sensor as the report has it. */
    fun describe(sensor: Sensor): JSONObject = JSONObject()
        .put("type", sensor.stringType)
        .put("name", sensor.name)
        .put("vendor", sensor.vendor)
        .put("version", sensor.version)
        .put("wakeUp", sensor.isWakeUpSensor)
        .put("fifoReserved", sensor.fifoReservedEventCount)
        .put("fifoMax", sensor.fifoMaxEventCount)
        .put("minDelayUs", sensor.minDelay)
        .put("maxDelayUs", sensor.maxDelay)
        .put("mode", sensor.reportingMode)

    /**
     * The sampling period a registration asked for, in microseconds: one of
     * the `SensorManager.SENSOR_DELAY_*` constants is turned into the period
     * it stands for, as the platform does.
     */
    fun samplingMicros(requested: Int): Int = when (requested) {
        SensorManager.SENSOR_DELAY_FASTEST -> 0
        SensorManager.SENSOR_DELAY_GAME -> 20_000
        SensorManager.SENSOR_DELAY_UI -> 66_667
        SensorManager.SENSOR_DELAY_NORMAL -> 200_000
        else -> requested
    }
}
