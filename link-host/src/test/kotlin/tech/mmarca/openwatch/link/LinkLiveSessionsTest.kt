package tech.mmarca.openwatch.link

import dagger.Lazy
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Test
import tech.mmarca.openlink.OpenLinkDevice
import tech.mmarca.openlink.OpenLinkDeviceKind
import tech.mmarca.openlink.OpenLinkIntegration
import tech.mmarca.openlink.OpenLinkLiveSubscription
import tech.mmarca.openlink.OpenLinkRecordingMode
import tech.mmarca.openlink.OpenLinkRecordingRequest
import tech.mmarca.openlink.OpenLinkSampleType
import tech.mmarca.openlink.host.OpenLinkCaller
import tech.mmarca.openlink.host.OpenLinkHost

class LinkLiveSessionsTest {

    @Test
    fun `a streamed start reaches the devices`() {
        val host = mockk<OpenLinkHost>(relaxed = true)
        val devices = mockk<LinkDevices>(relaxed = true)
        val pixel = OpenLinkDevice("pixel", "Pixel", OpenLinkDeviceKind.WATCH, OpenLinkIntegration.WEAROS, supportsRecording = true)
        every { devices.devices } returns MutableStateFlow(listOf(pixel))
        // A scope that never runs: the session is registered and followed, no reading is awaited.
        val sessions = LinkLiveSessions(devices, mockk(relaxed = true), mockk(relaxed = true), Lazy { host }, CoroutineScope(StandardTestDispatcher()))
        val stream = OpenLinkRecordingRequest("stream-1", 8, 1_000L, "pixel", OpenLinkRecordingMode.STREAM)

        sessions.startRecording(stream)

        assertEquals(setOf("stream-1"), sessions.activity.value.keys)
        assertEquals(listOf("pixel"), sessions.activity.value.getValue("stream-1").devices.map { it.id })
    }

    @Test
    fun `heart rate out of Health Connect reaches only an app that may read heart rate there itself`() {
        val devices = mockk<LinkDevices>(relaxed = true)
        val strap = OpenLinkDevice(
            "strap", "Strap", OpenLinkDeviceKind("SENSOR"), OpenLinkIntegration("BLE_STANDARD"),
            supportsRecording = true, liveSampleTypes = setOf(OpenLinkSampleType.HEART_RATE),
        )
        val earbuds = OpenLinkDevice(
            "earbuds", "AirPods Pro", OpenLinkDeviceKind("EARBUDS"), OpenLinkIntegration("LIBREPODS"),
            supportsRecording = true,
            liveSampleTypes = setOf(OpenLinkSampleType.HEART_RATE),
            storedLiveSampleTypes = setOf(OpenLinkSampleType.HEART_RATE),
        )
        every { devices.devices } returns MutableStateFlow(listOf(strap, earbuds))
        val sessions = LinkLiveSessions(devices, mockk(relaxed = true), mockk(relaxed = true), Lazy { mockk<OpenLinkHost>(relaxed = true) }, CoroutineScope(StandardTestDispatcher()))

        sessions.subscribe(OpenLinkLiveSubscription("no-grant"))
        sessions.subscribe(OpenLinkLiveSubscription("granted"), callerReads = setOf(OpenLinkSampleType.HEART_RATE))

        assertEquals(listOf("strap"), sessions.activity.value.getValue("no-grant").devices.map { it.id })
        assertEquals(listOf("strap", "earbuds"), sessions.activity.value.getValue("granted").devices.map { it.id })
    }

    @Test
    fun `an app's Health Connect reads are what Android granted it`() {
        val heartRate = "android.permission.health.READ_HEART_RATE"
        val reads = LinkHealthReads { permission, packageName -> packageName == "tech.mmarca.openvitals" && permission == heartRate }

        assertEquals(setOf(OpenLinkSampleType.HEART_RATE), reads.of(OpenLinkCaller(10_123, "tech.mmarca.openvitals", "ab")))
        assertEquals(emptySet<OpenLinkSampleType>(), reads.of(OpenLinkCaller(10_124, "com.example.other", "cd")))
    }
}
