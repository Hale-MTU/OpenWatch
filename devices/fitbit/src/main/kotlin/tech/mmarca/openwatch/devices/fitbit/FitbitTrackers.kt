package tech.mmarca.openwatch.devices.fitbit

import java.nio.ByteBuffer
import java.util.UUID
import tech.mmarca.openwatch.devices.core.DeviceClassification
import tech.mmarca.openwatch.devices.core.DeviceClassifier
import tech.mmarca.openwatch.domain.model.BleDeviceKind
import tech.mmarca.openwatch.domain.model.BleDiscoveredDevice
import tech.mmarca.openwatch.domain.model.DeviceIntegration

/** The family's names. Its id and its record ids are stored (the registry, Health Connect): do not rename them. */
object FitbitTrackers {

    /** The family's persisted name: its devices' `integration`, its key in the `DeviceFamily` map. */
    const val FAMILY_ID = "FITBIT"

    val INTEGRATION = DeviceIntegration(FAMILY_ID)

    /** The service a tracker advertises: the number the Bluetooth SIG gave Fitbit. */
    const val ADVERTISED_SERVICE = "0000fd62-0000-1000-8000-00805f9b34fb"

    /** A tracker's Gattlink service, what it is written to through, and what it answers with. */
    val GATTLINK: UUID = UUID.fromString("abbaff00-e56a-484c-b832-8b17cf6cbfe8")
    val GATTLINK_WRITE: UUID = UUID.fromString("abbaff01-e56a-484c-b832-8b17cf6cbfe8")
    val GATTLINK_NOTIFY: UUID = UUID.fromString("abbaff02-e56a-484c-b832-8b17cf6cbfe8")

    /** Where a phone confirms it knows the tracker's services: a characteristic to read, which names the one to write to. */
    val CONFIRMATION: UUID = UUID.fromString("ac2f0045-8182-4be5-91e0-2992e6b40ebb")
    val CONFIRMATION_POINTER: UUID = UUID.fromString("ac2f0145-8182-4be5-91e0-2992e6b40ebb")

    /** Bluetooth's own characteristic by which a device says its services changed. */
    val SERVICES_CHANGED: UUID = UUID.fromString("00002a05-0000-1000-8000-00805f9b34fb")

    /** The characteristic [pointer], the value of [CONFIRMATION_POINTER], names; null when it names none. */
    fun namedBy(pointer: ByteArray): UUID? =
        if (pointer.size == 16) ByteBuffer.wrap(pointer).run { UUID(long, long) } else null

    /** What a tracker's name starts with: its model, which its number or edition follows. */
    private val NAME_PREFIXES = listOf("charge ", "inspire ", "versa ", "sense ", "luxe ", "ace ")

    fun isTrackerName(name: String?): Boolean {
        val lower = name?.trim()?.lowercase() ?: return false
        return "fitbit" in lower || lower == "luxe" || lower == "sense" || NAME_PREFIXES.any { lower.startsWith(it) }
    }
}

/**
 * Claims a device for the family by the service it advertises, or by its name. Registered as a
 * watch, which is how OpenVitals shows a wrist device of OpenWatch, tracker or not. One that
 * broadcasts its heart rate may be added as a strap too: that needs no key.
 */
class FitbitDeviceClassifier : DeviceClassifier {

    override fun classify(device: BleDiscoveredDevice): DeviceClassification? =
        if (FitbitTrackers.ADVERTISED_SERVICE in device.advertisedServiceUuids || FitbitTrackers.isTrackerName(device.name)) {
            DeviceClassification(integration = FitbitTrackers.INTEGRATION, kind = BleDeviceKind.WATCH, alsoSensor = true)
        } else {
            null
        }
}
