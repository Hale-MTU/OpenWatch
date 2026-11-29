package tech.mmarca.openwatch.wear.vendor.samsung

import android.os.Build
import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import tech.mmarca.openwatch.wear.samsung.RecordedValue

/**
 * The recorded callbacks ([RecordedCallbacks]) on a watch: read through the
 * watch's own [Parcel], and compared with what its framework writes for the
 * same points, so the recording is known to be the layout the platform sends.
 */
@RunWith(AndroidJUnit4::class)
class SamsungRecordedParcelDeviceTest {

    @Test
    fun recordedCallbacksReadThroughTheWatchsParcel() {
        for (callback in RecordedCallbacks.ALL) {
            val bytes = callback.bytes
            val parcel = Parcel.obtain()
            try {
                parcel.unmarshall(bytes, 0, bytes.size)
                parcel.setDataPosition(0)

                val point = SamsungHealthPlatform.readPoints(parcel).single()

                assertEquals(callback.epochMillis, point.epochMillis)
                assertEquals(callback.ints, point.ints.toList())
            } finally {
                parcel.recycle()
            }
        }
    }

    @Test
    fun theValueIsWrittenUnderTheNameTheRecordingCarries() {
        // Parcel.writeList writes this name before each value: a moved or renamed class would write other bytes.
        assertEquals(RecordedCallbacks.VALUE_CLASS, RecordedValue::class.java.name)
    }

    @Test
    fun thisWatchWritesTheRecordedLayout() {
        // Android 13 put a length before each value of a written list.
        val recorded = if (Build.VERSION.SDK_INT >= 33) RecordedCallbacks.HEART_RATE_API_33 else RecordedCallbacks.HEART_RATE_API_30
        val parcel = Parcel.obtain()
        try {
            parcel.writeInt(1) // one point
            parcel.writeInt(1) // present
            parcel.writeLong(recorded.epochMillis)
            parcel.writeList(recorded.ints.map(::RecordedValue))

            assertArrayEquals(recorded.bytes, parcel.marshall())
        } finally {
            parcel.recycle()
        }
    }
}
